package com.example;

// [ServerMode] G.711 PCMU (u-law) and PCMA (a-law) <-> 16-bit linear PCM codec helpers
public final class AudioCodecUtil {

    public static final int PT_PCMU = 0;
    public static final int PT_PCMA = 8;

    private static final short[] ULAW_TO_PCM = new short[256];
    private static final short[] ALAW_TO_PCM = new short[256];

    static {
        for (int i = 0; i < 256; i++) {
            ULAW_TO_PCM[i] = decodeUlaw((byte) i);
            ALAW_TO_PCM[i] = decodeAlaw((byte) i);
        }
    }

    public static void pcm16ToPcmu(byte[] pcm, int pcmLen, byte[] out, int outOffset, int maxSamples) {
        int samples = Math.min(pcmLen / 2, maxSamples);
        for (int i = 0; i < samples; i++) {
            int lo = pcm[i * 2] & 0xff;
            int hi = pcm[i * 2 + 1];
            short s = (short) ((hi << 8) | lo);
            out[outOffset + i] = linearToUlaw(s);
        }
        for (int i = samples; i < maxSamples; i++) {
            out[outOffset + i] = (byte) 0xFF;
        }
    }

    public static void pcm16ToPcma(byte[] pcm, int pcmLen, byte[] out, int outOffset, int maxSamples) {
        int samples = Math.min(pcmLen / 2, maxSamples);
        for (int i = 0; i < samples; i++) {
            int lo = pcm[i * 2] & 0xff;
            int hi = pcm[i * 2 + 1];
            short s = (short) ((hi << 8) | lo);
            out[outOffset + i] = linearToAlaw(s);
        }
        for (int i = samples; i < maxSamples; i++) {
            out[outOffset + i] = (byte) 0xD5;
        }
    }

    public static void pcmuToPcm16(byte[] packet, int off, int payloadLen, byte[] outPcm) {
        int samples = Math.min(outPcm.length / 2, payloadLen);
        for (int i = 0; i < samples; i++) {
            short s = ULAW_TO_PCM[packet[off + i] & 0xff];
            outPcm[i * 2] = (byte) (s & 0xff);
            outPcm[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
        }
    }

    public static void pcmaToPcm16(byte[] packet, int off, int payloadLen, byte[] outPcm) {
        int samples = Math.min(outPcm.length / 2, payloadLen);
        for (int i = 0; i < samples; i++) {
            short s = ALAW_TO_PCM[packet[off + i] & 0xff];
            outPcm[i * 2] = (byte) (s & 0xff);
            outPcm[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
        }
    }

    public static void transcodePayload(int srcPt, byte[] srcPacket, int srcOff, int payloadLen,
                                        int dstPt, byte[] dstBuf, int dstOff) {
        if (srcPt == dstPt) {
            System.arraycopy(srcPacket, srcOff, dstBuf, dstOff, payloadLen);
            return;
        }
        for (int i = 0; i < payloadLen; i++) {
            int idx = srcPacket[srcOff + i] & 0xff;
            short linear = (srcPt == PT_PCMA) ? ALAW_TO_PCM[idx] : ULAW_TO_PCM[idx];
            dstBuf[dstOff + i] = (dstPt == PT_PCMA) ? linearToAlaw(linear) : linearToUlaw(linear);
        }
    }

    public static byte silenceByte(int payloadType) {
        return payloadType == PT_PCMA ? (byte) 0xD5 : (byte) 0xFF;
    }

    public static byte linearToUlaw(short pcmVal) {
        int sign = pcmVal < 0 ? 0x80 : 0;
        int v = pcmVal < 0 ? -pcmVal : pcmVal;
        if (v > 32635) v = 32635;
        v += 132;
        int exp = 7;
        for (int mask = 0x4000; (v & mask) == 0 && exp > 0; mask >>= 1) {
            exp--;
        }
        int mant = (v >> (exp + 3)) & 0x0f;
        return (byte) ~(sign | (exp << 4) | mant);
    }

    public static short decodeUlaw(byte u) {
        int x = (~u) & 0xff;
        int sign = x & 0x80;
        int exp = (x >> 4) & 7;
        int mant = x & 15;
        int v = ((mant << 3) + 132) << exp;
        v -= 132;
        return (short) (sign != 0 ? -v : v);
    }

    public static byte linearToAlaw(short pcmVal) {
        int mask;
        int seg;
        int aval;
        int v = pcmVal;
        if (v >= 0) {
            mask = 0xD5;
        } else {
            mask = 0x55;
            v = -v - 1;
            if (v < 0) v = 32767;
        }
        if (v > 32767) v = 32767;
        if (v >= 256) {
            seg = 7;
            for (int m = 0x4000; (v & m) == 0 && seg > 1; m >>= 1) {
                seg--;
            }
            aval = ((seg) << 4) | ((v >> (seg + 3)) & 0x0F);
        } else {
            aval = v >> 4;
        }
        return (byte) (aval ^ mask);
    }

    public static short decodeAlaw(byte a) {
        int x = (a & 0xff) ^ 0x55;
        int sign = x & 0x80;
        int seg = (x >> 4) & 7;
        int quant = x & 0x0f;
        int sample = (quant << 4) + 8;
        if (seg != 0) {
            sample += 0x100;
            if (seg > 1) sample <<= (seg - 1);
        }
        return (short) (sign != 0 ? sample : -sample);
    }

    private AudioCodecUtil() {}
}
