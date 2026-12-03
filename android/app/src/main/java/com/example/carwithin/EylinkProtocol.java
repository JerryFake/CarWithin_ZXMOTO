package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// ZXMOTO（EYLink / EryaNet）镜像协议。参照 CarWithin iOS `App/EylinkOutput.swift`
// 与 docs/ZXMOTO-EYLINK-PROTOCOL.md 实现；数值字段一律小端。
import java.nio.charset.StandardCharsets;

final class EylinkProtocol {
    static final int PORT_MIRROR = 11111;
    static final int PORT_CONTROL = 11113;
    static final int FUNCTION_VIDEO = 0;
    static final int FUNCTION_MIRROR_START = 4;
    static final int FUNCTION_MIRROR_STOP = 5;
    static final int FUNCTION_WIDTH_HEIGHT = 6;
    /** MIRROR_START 携带的手机窗口长边上限（官方 Android 用 WindowUtil 的值）。 */
    static final int MAX_MIRROR_REQUEST = 2560;
    /** OK 包回报的画面上限/下限，低于下限视为无效参数。 */
    static final int MIN_MEDIA_SIZE = 160;

    private EylinkProtocol() {}

    /** 12 字节包头 `AA BB CC func 00 00 00 00` + payload，长度字段为小端 uint32。 */
    static byte[] packet(int function, byte[] payload) {
        byte[] body = payload == null ? new byte[0] : payload;
        byte[] out = new byte[12 + body.length];
        out[0] = (byte) 0xAA;
        out[1] = (byte) 0xBB;
        out[2] = (byte) 0xCC;
        out[3] = (byte) function;
        putLe32(out, 8, body.length);
        System.arraycopy(body, 0, out, 12, body.length);
        return out;
    }

    static byte[] mirrorStart(int width, int height) {
        byte[] payload = new byte[4];
        putLe16(payload, 0, Math.min(width, height));
        putLe16(payload, 2, Math.max(width, height));
        return packet(FUNCTION_MIRROR_START, payload);
    }

    /** 官方 App 每 2 秒补发一次当前手机窗口尺寸（长边在前）。 */
    static byte[] widthHeight(int width, int height) {
        byte[] payload = new byte[4];
        putLe16(payload, 0, width);
        putLe16(payload, 2, height);
        return packet(FUNCTION_WIDTH_HEIGHT, payload);
    }

    static byte[] video(byte[] frame, long timestamp) {
        byte[] payload = new byte[4 + frame.length];
        putLe32(payload, 0, (int) timestamp);
        System.arraycopy(frame, 0, payload, 4, frame.length);
        return packet(FUNCTION_VIDEO, payload);
    }

    static byte[] mirrorStop() {
        return packet(FUNCTION_MIRROR_STOP, new byte[0]);
    }

    /** 与 iOS `EylinkProfile.mirrorRequest` 一致：长边压到 2560 内、向下取偶、最小 160。 */
    static int[] mirrorRequest(int width, int height) {
        int w = width;
        int h = height;
        int longest = Math.max(w, h);
        if (longest > MAX_MIRROR_REQUEST) {
            double scale = MAX_MIRROR_REQUEST / (double) longest;
            w = (int) Math.round(w * scale);
            h = (int) Math.round(h * scale);
        }
        w -= w % 2;
        h -= h % 2;
        return new int[]{Math.max(MIN_MEDIA_SIZE, w), Math.max(MIN_MEDIA_SIZE, h)};
    }

    /** 仪表 `OK` 包：`'O','K'` + 4 个 LE16 尺寸 + uint8 FPS + LE16 kbps。 */
    record Ok(int portraitWidth, int portraitHeight, int landscapeWidth, int landscapeHeight,
              int fps, int bitrateKbps) {
        boolean hasLandscape() {
            return landscapeWidth > 0 && landscapeHeight > 0;
        }

        int width() {
            return hasLandscape() ? landscapeWidth : portraitWidth;
        }

        int height() {
            return hasLandscape() ? landscapeHeight : portraitHeight;
        }

        /** 奇数宽度 +1；官方 App 直接复用 OK 值，仅做偶数对齐。 */
        int encodeWidth() {
            int w = Math.max(MIN_MEDIA_SIZE, width());
            return w % 2 == 0 ? w : w + 1;
        }

        int encodeHeight() {
            int h = Math.max(MIN_MEDIA_SIZE, height());
            return h % 2 == 0 ? h : h + 1;
        }

        int encodeFps() {
            return Math.max(1, Math.min(60, fps));
        }

        int encodeBitrate(int fallback) {
            return bitrateKbps > 0 ? bitrateKbps * 1000 : fallback;
        }
    }

    static Ok parseOk(byte[] bytes) {
        if (bytes == null || bytes.length < 13) return null;
        if (bytes[0] != 'O' || bytes[1] != 'K') return null;
        Ok ok = new Ok(le16(bytes, 2), le16(bytes, 4), le16(bytes, 6), le16(bytes, 8),
            bytes[10] & 0xFF, le16(bytes, 11));
        if (ok.width() < MIN_MEDIA_SIZE || ok.height() < MIN_MEDIA_SIZE || ok.fps() <= 0) return null;
        return ok;
    }

    /** 心跳 JSON：`0x0F` 帧 payload，含 `ver` 和仪表时间 `timestamp`。 */
    record Heartbeat(String ver, long timestamp) {}

    static Heartbeat heartbeat(byte[] payload) {
        if (payload == null || payload.length == 0) return null;
        String text = new String(payload, StandardCharsets.UTF_8).trim();
        if (!text.startsWith("{")) return null;
        return new Heartbeat(jsonString(text, "ver"), jsonLong(text, "timestamp"));
    }

    /** 心跳 JSON 很小，直接取字段，避免单元测试依赖 android.jar 的 JSONObject 桩。 */
    private static String jsonString(String text, String key) {
        int at = text.indexOf("\"" + key + "\"");
        if (at < 0) return "";
        int colon = text.indexOf(':', at);
        if (colon < 0) return "";
        int quote = text.indexOf('"', colon + 1);
        if (quote < 0) return "";
        int end = text.indexOf('"', quote + 1);
        return end < 0 ? "" : text.substring(quote + 1, end);
    }

    private static long jsonLong(String text, String key) {
        int at = text.indexOf("\"" + key + "\"");
        if (at < 0) return 0;
        int colon = text.indexOf(':', at);
        if (colon < 0) return 0;
        int end = colon + 1;
        while (end < text.length() && " \t\r\n\"".indexOf(text.charAt(end)) >= 0) end++;
        int start = end;
        if (start < text.length() && (text.charAt(start) == '-' || Character.isDigit(text.charAt(start)))) {
            while (end < text.length() && Character.isDigit(text.charAt(end))) end++;
            try {
                return Long.parseLong(text.substring(start, end));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        // timestamp 也可能是带引号的字符串。
        return start < text.length() && text.charAt(start) == '"'
            ? jsonString(text, key).isEmpty() ? 0 : parseLongOrZero(jsonString(text, key))
            : 0;
    }

    private static long parseLongOrZero(String text) {
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    static String hex(byte[] bytes, int limit) {
        int count = Math.min(bytes.length, limit);
        StringBuilder out = new StringBuilder(count * 3);
        for (int i = 0; i < count; i++) {
            if (i > 0) out.append(' ');
            out.append(String.format("%02X", bytes[i] & 0xFF));
        }
        if (bytes.length > count) out.append(" …");
        return out.toString();
    }

    static int le16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) | (bytes[offset + 1] & 0xFF) << 8;
    }

    static int le32(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF)
            | (bytes[offset + 1] & 0xFF) << 8
            | (bytes[offset + 2] & 0xFF) << 16
            | (bytes[offset + 3] & 0xFF) << 24;
    }

    private static void putLe16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) (value & 0xFF);
        bytes[offset + 1] = (byte) ((value >> 8) & 0xFF);
    }

    private static void putLe32(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) (value & 0xFF);
        bytes[offset + 1] = (byte) ((value >> 8) & 0xFF);
        bytes[offset + 2] = (byte) ((value >> 16) & 0xFF);
        bytes[offset + 3] = (byte) ((value >> 24) & 0xFF);
    }
}
