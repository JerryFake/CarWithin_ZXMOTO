package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// ZXMOTO（EYLink / EryaNet）协议的字节级单元测试：字段全部小端。
// 不依赖 org.json（android.jar 在 JVM 单测里只有抛 Stub 的桩）。

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class EylinkProtocolTest {
    @Test
    public void packetWritesHeaderAndLittleEndianLength() {
        byte[] bytes = EylinkProtocol.packet(EylinkProtocol.FUNCTION_VIDEO, new byte[]{0x01, 0x02, 0x03});
        assertEquals(15, bytes.length);
        assertEquals((byte) 0xAA, bytes[0]);
        assertEquals((byte) 0xBB, bytes[1]);
        assertEquals((byte) 0xCC, bytes[2]);
        assertEquals(0, bytes[3]);
        assertEquals(0, bytes[4]);
        assertEquals(3, EylinkProtocol.le32(bytes, 8));
        assertEquals(0x01, bytes[12]);
    }

    @Test
    public void mirrorStartPutsMinThenMax() {
        byte[] bytes = EylinkProtocol.mirrorStart(800, 1600);
        assertEquals(16, bytes.length);
        assertEquals(EylinkProtocol.FUNCTION_MIRROR_START, bytes[3] & 0xFF);
        assertEquals(4, EylinkProtocol.le32(bytes, 8));
        assertEquals(800, EylinkProtocol.le16(bytes, 12));
        assertEquals(1600, EylinkProtocol.le16(bytes, 14));
    }

    @Test
    public void widthHeightPutsWidthThenHeight() {
        byte[] bytes = EylinkProtocol.widthHeight(1600, 736);
        assertEquals(EylinkProtocol.FUNCTION_WIDTH_HEIGHT, bytes[3] & 0xFF);
        assertEquals(1600, EylinkProtocol.le16(bytes, 12));
        assertEquals(736, EylinkProtocol.le16(bytes, 14));
    }

    @Test
    public void videoPrefixesTimestampBeforeAnnexB() {
        byte[] frame = {0x00, 0x00, 0x00, 0x01, 0x65};
        byte[] bytes = EylinkProtocol.video(frame, 1234);
        assertEquals(EylinkProtocol.FUNCTION_VIDEO, bytes[3] & 0xFF);
        assertEquals(4 + frame.length, EylinkProtocol.le32(bytes, 8));
        assertEquals(1234, EylinkProtocol.le32(bytes, 12));
        assertArrayEquals(frame, java.util.Arrays.copyOfRange(bytes, 16, bytes.length));
    }

    @Test
    public void mirrorStopIsTwelveByteEmptyPacket() {
        byte[] bytes = EylinkProtocol.mirrorStop();
        assertEquals(12, bytes.length);
        assertEquals(EylinkProtocol.FUNCTION_MIRROR_STOP, bytes[3] & 0xFF);
        assertEquals(0, EylinkProtocol.le32(bytes, 8));
    }

    @Test
    public void mirrorRequestKeepsSmallEvenSizes() {
        assertArrayEquals(new int[]{800, 368}, EylinkProtocol.mirrorRequest(800, 368));
    }

    @Test
    public void mirrorRequestScalesDownToLimit() {
        assertArrayEquals(new int[]{2560, 1706}, EylinkProtocol.mirrorRequest(3000, 2000));
    }

    @Test
    public void mirrorRequestMakesOddSizesEvenAndHonorsMinimum() {
        assertArrayEquals(new int[]{800, 368}, EylinkProtocol.mirrorRequest(801, 369));
        assertArrayEquals(new int[]{160, 160}, EylinkProtocol.mirrorRequest(100, 120));
    }

    @Test
    public void parseOkPrefersLandscapeAndConvertsKbps() {
        EylinkProtocol.Ok ok = EylinkProtocol.parseOk(okBytes(368, 800, 800, 368, 30, 3000));
        assertTrue(ok.hasLandscape());
        assertEquals(800, ok.width());
        assertEquals(368, ok.height());
        assertEquals(800, ok.encodeWidth());
        assertEquals(368, ok.encodeHeight());
        assertEquals(30, ok.encodeFps());
        assertEquals(3_000_000, ok.encodeBitrate(4_000_000));
    }

    @Test
    public void parseOkFallsBackToPortrait() {
        EylinkProtocol.Ok ok = EylinkProtocol.parseOk(okBytes(800, 368, 0, 0, 25, 2000));
        assertFalse(ok.hasLandscape());
        assertEquals(800, ok.width());
        assertEquals(368, ok.height());
    }

    @Test
    public void parseOkRoundsOddSizesUp() {
        EylinkProtocol.Ok ok = EylinkProtocol.parseOk(okBytes(0, 0, 801, 369, 30, 2000));
        assertEquals(802, ok.encodeWidth());
        assertEquals(370, ok.encodeHeight());
    }

    @Test
    public void parseOkClampsFpsAndFallsBackToProfileBitrate() {
        EylinkProtocol.Ok ok = EylinkProtocol.parseOk(okBytes(0, 0, 800, 368, 90, 0));
        assertEquals(60, ok.encodeFps());
        assertEquals(4_000_000, ok.encodeBitrate(4_000_000));
    }

    @Test
    public void parseOkRejectsInvalidPackets() {
        assertNull(EylinkProtocol.parseOk(null));
        assertNull(EylinkProtocol.parseOk(new byte[]{'O', 'K', 1, 2}));
        byte[] badMagic = okBytes(0, 0, 800, 368, 30, 2000);
        badMagic[0] = 'X';
        assertNull(EylinkProtocol.parseOk(badMagic));
        assertNull(EylinkProtocol.parseOk(okBytes(0, 0, 800, 368, 0, 2000)));
        assertNull(EylinkProtocol.parseOk(okBytes(0, 0, 100, 100, 30, 2000)));
    }

    @Test
    public void heartbeatReadsVerAndNumericTimestamp() {
        byte[] json = "{\"ver\":\"1.2.3\",\"ack\":1,\"timestamp\":12345}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        EylinkProtocol.Heartbeat heartbeat = EylinkProtocol.heartbeat(json);
        assertEquals("1.2.3", heartbeat.ver());
        assertEquals(12345, heartbeat.timestamp());
    }

    @Test
    public void heartbeatReadsQuotedTimestamp() {
        byte[] json = "{\"ver\":\"1.0.9\",\"timestamp\":\"98765\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(98765, EylinkProtocol.heartbeat(json).timestamp());
    }

    @Test
    public void heartbeatRejectsNonJsonPayload() {
        assertNull(EylinkProtocol.heartbeat(null));
        assertNull(EylinkProtocol.heartbeat(new byte[0]));
        assertNull(EylinkProtocol.heartbeat("hello".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private static byte[] okBytes(int portraitWidth, int portraitHeight, int landscapeWidth,
                                  int landscapeHeight, int fps, int kbps) {
        byte[] bytes = new byte[13];
        bytes[0] = 'O';
        bytes[1] = 'K';
        putLe16(bytes, 2, portraitWidth);
        putLe16(bytes, 4, portraitHeight);
        putLe16(bytes, 6, landscapeWidth);
        putLe16(bytes, 8, landscapeHeight);
        bytes[10] = (byte) fps;
        putLe16(bytes, 11, kbps);
        return bytes;
    }

    private static void putLe16(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
    }
}
