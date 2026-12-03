package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// EYLink 镜像通道：TCP 11111 连接、MIRROR_START 握手、OK 参数协商、视频帧发送、
// WIDTH_HEIGHT 补发与仪表心跳监控。传输骨架参照 Kove450RRConnection。
import android.os.SystemClock;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class EylinkConnection implements AutoCloseable {
    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int START_RETRY_MS = 500;
    private static final int START_MAX_ATTEMPTS = 15;
    private static final long HANDSHAKE_TIMEOUT_MS = 8000;
    private static final long SIZE_REPORT_INTERVAL_MS = 2000;
    private static final long HEARTBEAT_WARN_MS = 6000;
    private static final long HEARTBEAT_TIMEOUT_MS = 30000;
    private static final int MAX_HEARTBEAT = 2048;

    private final P2pController.Route route;
    private final MirrorSession.Listener listener;
    private final int requestWidth;
    private final int requestHeight;
    private final Socket socket = new Socket();
    private final CountDownLatch negotiated = new CountDownLatch(1);

    private volatile boolean closed;
    private volatile EylinkProtocol.Ok ok;
    private volatile IOException failure;
    private volatile long startTime;
    private volatile long lastHeartbeat;
    private volatile long lastHeartbeatWarn;
    private volatile long carTime;
    private volatile boolean loggedHeartbeat;
    private volatile boolean loggedVersion;
    private volatile boolean loggedTp;
    private volatile boolean waitingForIdrAfterLag;
    private volatile long lastSizeReport;
    private volatile int sentStarts;
    private volatile long sentFrames;
    private volatile long sentBytes;
    private Thread reader;

    EylinkConnection(P2pController.Route route, MirrorSession.Listener listener,
                     int screenWidth, int screenHeight) {
        this.route = route;
        this.listener = listener;
        int[] request = EylinkProtocol.mirrorRequest(screenWidth, screenHeight);
        this.requestWidth = request[0];
        this.requestHeight = request[1];
    }

    /** 连接镜像端口并完成 MIRROR_START / OK 协商；超时抛 IOException。 */
    void start() throws IOException {
        connect();
        long deadline = SystemClock.elapsedRealtime() + HANDSHAKE_TIMEOUT_MS;
        int attempts = 0;
        while (!closed && ok == null && attempts < START_MAX_ATTEMPTS
            && SystemClock.elapsedRealtime() < deadline) {
            attempts++;
            sendMirrorStart();
            try {
                if (negotiated.await(START_RETRY_MS, TimeUnit.MILLISECONDS)) break;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (ok == null) {
            throw new IOException(closed ? "已停止"
                : "仪表未响应投屏请求（已重发 " + attempts + " 次 MIRROR_START），请确认仪表在投屏导航页面");
        }
        listener.log("EYLink 已协商 " + ok.encodeWidth() + "×" + ok.encodeHeight()
            + " @ " + ok.encodeFps() + " FPS，" + ok.encodeBitrate(4_000_000) / 1000 + " kbps");
        lastSizeReport = SystemClock.elapsedRealtime();
        checkHealth();
    }

    private void connect() throws IOException {
        if (route.network() != null) route.network().bindSocket(socket);
        socket.bind(new InetSocketAddress(route.local(), 0));
        socket.connect(new InetSocketAddress(route.remote(), EylinkProtocol.PORT_MIRROR), CONNECT_TIMEOUT_MS);
        socket.setTcpNoDelay(true);
        try {
            socket.setReceiveBufferSize(512 * 1024);
            socket.setSendBufferSize(512 * 1024);
        } catch (Exception ignored) {
            // 部分设备忽略缓冲区设置，不影响协议。
        }
        listener.log("EYLink 镜像 TCP " + route.local().getHostAddress() + " → "
            + route.remote().getHostAddress() + ":" + EylinkProtocol.PORT_MIRROR + " 已连接");
        reader = new Thread(this::readLoop, "eylink-read");
        reader.setDaemon(true);
        reader.start();
    }

    /** 每次重发都重置视频时间戳基准（官方 App 的 sendStartMirror 行为）。 */
    private void sendMirrorStart() throws IOException {
        startTime = SystemClock.elapsedRealtime();
        waitingForIdrAfterLag = false;
        write(EylinkProtocol.mirrorStart(requestWidth, requestHeight));
        if (sentStarts++ == 0) {
            listener.log("EYLink 已发送 MIRROR_START（" + requestWidth + "×" + requestHeight + "，等待仪表 OK）");
        }
    }

    private void readLoop() {
        try {
            InputStream in = socket.getInputStream();
            while (!closed) {
                int first = in.read();
                if (first < 0) throw new IOException("镜像通道已关闭");
                if (first == 0x4F) { // 'O'
                    int second = in.read();
                    if (second < 0) throw new IOException("镜像通道已关闭");
                    if (second == 0x4B) { // 'K'
                        byte[] packet = new byte[13];
                        packet[0] = (byte) 0x4F;
                        packet[1] = (byte) 0x4B;
                        readFully(in, packet, 2, 11);
                        handleOk(packet);
                    }
                } else if (first == 0x54) { // 'T' — TP 旧格式
                    int second = in.read();
                    if (second < 0) throw new IOException("镜像通道已关闭");
                    if (second == 0x50) {
                        readFully(in, new byte[13], 0, 13);
                        if (!loggedTp) {
                            loggedTp = true;
                            listener.log("EYLink 仪表使用 TP 旧格式，暂不支持");
                        }
                    }
                } else if (first == 0xAA) {
                    int second = in.read();
                    if (second < 0) throw new IOException("镜像通道已关闭");
                    if (second != 0xBB) continue;
                    int third = in.read();
                    if (third < 0) throw new IOException("镜像通道已关闭");
                    if (third != 0xCC) continue;
                    int fourth = in.read();
                    if (fourth < 0) throw new IOException("镜像通道已关闭");
                    if (fourth != 0x0F) continue;
                    byte[] header = new byte[8];
                    readFully(in, header, 0, 8);
                    int length = EylinkProtocol.le32(header, 4);
                    if (length < 0 || length > MAX_HEARTBEAT) continue;
                    byte[] payload = new byte[length];
                    if (length > 0) readFully(in, payload, 0, length);
                    handleHeartbeat(payload);
                }
                // 其他字节：丢弃后按首字节重新同步。
            }
        } catch (Exception error) {
            if (closed) return;
            failure = error instanceof IOException io ? io : new IOException(error.getMessage(), error);
            negotiated.countDown();
        }
    }

    private void handleOk(byte[] packet) {
        EylinkProtocol.Ok parsed = EylinkProtocol.parseOk(packet);
        listener.log("EYLink OK 原始字节：" + EylinkProtocol.hex(packet, 13));
        if (parsed == null) {
            listener.log("EYLink 仪表返回了无效画面参数");
            return;
        }
        listener.log("EYLink OK 参数：portrait " + parsed.portraitWidth() + "×" + parsed.portraitHeight()
            + "，landscape " + parsed.landscapeWidth() + "×" + parsed.landscapeHeight()
            + "，fps " + parsed.fps() + "，" + parsed.bitrateKbps() + " kbps");
        if (ok != null) return;
        ok = parsed;
        negotiated.countDown();
    }

    private void handleHeartbeat(byte[] payload) {
        if (payload == null || payload.length == 0) return;
        long now = SystemClock.elapsedRealtime();
        if (lastHeartbeat > 0) {
            long gap = now - lastHeartbeat;
            if (gap > HEARTBEAT_WARN_MS && now - lastHeartbeatWarn > 10_000) {
                lastHeartbeatWarn = now;
                listener.log("EYLink 仪表心跳间隔异常：" + String.format(java.util.Locale.US, "%.1f", gap / 1000.0)
                    + " 秒（正常约 1–2 秒），仪表侧可能卡顿");
            }
        }
        lastHeartbeat = now;
        EylinkProtocol.Heartbeat heartbeat = EylinkProtocol.heartbeat(payload);
        if (heartbeat == null) return;
        if (!loggedHeartbeat) {
            loggedHeartbeat = true;
            String text = new String(payload, StandardCharsets.UTF_8);
            listener.log("EYLink 心跳原文：" + (text.length() > 300 ? text.substring(0, 300) : text));
        }
        if (heartbeat.timestamp() != 0) carTime = heartbeat.timestamp();
        if (!heartbeat.ver().isEmpty() && !loggedVersion) {
            loggedVersion = true;
            listener.log("EYLink 仪表心跳 ver=" + heartbeat.ver());
        }
    }

    /** 每个编码循环调用：心跳超时检查 + 每 2 秒补发 WIDTH_HEIGHT。 */
    void tick(long now) throws IOException {
        if (closed) throw new IOException("已停止");
        if (failure != null) throw failure;
        long last = lastHeartbeat;
        if (last > 0 && now - last > HEARTBEAT_TIMEOUT_MS) {
            throw new IOException("EYLink 仪表心跳超时（" + (now - last) / 1000 + " 秒无心跳），请检查仪表投屏页面");
        }
        if (now - lastSizeReport >= SIZE_REPORT_INTERVAL_MS) {
            lastSizeReport = now;
            write(EylinkProtocol.widthHeight(Math.max(requestWidth, requestHeight),
                Math.min(requestWidth, requestHeight)));
        }
    }

    /** 发送一帧 Annex-B H.264；仪表时钟跑远时先丢非关键帧直到下一个 IDR。 */
    void sendVideo(byte[] frame, long timestamp, boolean keyframe) throws IOException {
        if (closed) throw new IOException("已停止");
        if (failure != null) throw failure;
        long instrumentTime = carTime;
        if (instrumentTime != 0) {
            long lag = Math.abs(timestamp - instrumentTime);
            if (lag > 60_000L) {
                carTime = 0;
                listener.log("EYLink 仪表时间戳与本地时间轴不同，已关闭追帧判断（仪表值 " + instrumentTime + "）");
            } else if (lag > 2000L) {
                waitingForIdrAfterLag = true;
            }
        }
        if (waitingForIdrAfterLag) {
            if (!keyframe) return;
            waitingForIdrAfterLag = false;
        }
        byte[] packet = EylinkProtocol.video(frame, timestamp);
        write(packet);
        sentFrames++;
        sentBytes += packet.length;
    }

    /** 视频时间戳 = 当前时刻距最近一次 MIRROR_START 的毫秒数。 */
    long timestamp(long now) {
        long start = startTime;
        return start == 0 ? 0 : Math.max(0, now - start);
    }

    int width() {
        return ok.encodeWidth();
    }

    int height() {
        return ok.encodeHeight();
    }

    int fps() {
        return ok.encodeFps();
    }

    int bitrate() {
        return ok.encodeBitrate(4_000_000);
    }

    long sentFrames() {
        return sentFrames;
    }

    long sentBytes() {
        return sentBytes;
    }

    private void checkHealth() throws IOException {
        if (failure != null) throw failure;
    }

    private synchronized void write(byte[] packet) throws IOException {
        OutputStream out = socket.getOutputStream();
        out.write(packet);
        out.flush();
    }

    private static void readFully(InputStream in, byte[] buffer, int offset, int length) throws IOException {
        int at = 0;
        while (at < length) {
            int read = in.read(buffer, offset + at, length - at);
            if (read < 0) throw new IOException("镜像通道已关闭");
            at += read;
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            if (socket.isConnected() && !socket.isClosed()) write(EylinkProtocol.mirrorStop());
        } catch (Exception ignored) {
            // 仪表已断开时无需再发 MIRROR_STOP。
        }
        try {
            socket.close();
        } catch (Exception ignored) {
            // 已关闭。
        }
        Thread thread = reader;
        if (thread != null) thread.interrupt();
    }
}
