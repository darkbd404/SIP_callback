package com.example;

import android.content.Context;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

// [ServerMode] Streams 8 kHz mono 16-bit PCM WAV voice prompts over RTP in 20 ms frames
public final class WavPromptPlayer {

    private static final String TAG = "SALAM_SERVER";
    private static final int FRAME_PCM_BYTES = 320; // 160 samples * 2 bytes = 20 ms at 8 kHz
    private static final int FRAME_SAMPLES = 160;
    private static final long FRAME_NS = 20_000_000L;

    public static void playAsync(final Context context, final CallLeg leg,
                                 final String promptName, final Runnable onFinished) {
        if (leg == null || leg.state != CallLeg.State.CONNECTED) {
            if (onFinished != null) onFinished.run();
            return;
        }

        stop(leg);
        leg.promptPlaying = true;

        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                boolean interrupted = false;
                try {
                    byte[] pcmData = loadPromptPcm(context, promptName);
                    if (pcmData == null || pcmData.length == 0) {
                        Log.w(TAG, "Prompt not found or empty: " + promptName);
                        return;
                    }

                    byte[] rtpPacket = new byte[12 + FRAME_SAMPLES];
                    long nextTick = System.nanoTime();
                    int offset = 0;

                    while (leg.promptPlaying &&
                           leg.state == CallLeg.State.CONNECTED &&
                           leg.rtpSocket != null &&
                           !leg.rtpSocket.isClosed() &&
                           offset < pcmData.length) {

                        int chunkLen = Math.min(FRAME_PCM_BYTES, pcmData.length - offset);
                        byte[] chunk = new byte[FRAME_PCM_BYTES];
                        System.arraycopy(pcmData, offset, chunk, 0, chunkLen);
                        offset += chunkLen;

                        int pt = leg.negotiatedPayloadType;
                        synchronized (leg.txLock) {
                            if (pt == AudioCodecUtil.PT_PCMA) {
                                AudioCodecUtil.pcm16ToPcma(chunk, chunkLen, rtpPacket, 12, FRAME_SAMPLES);
                            } else {
                                AudioCodecUtil.pcm16ToPcmu(chunk, chunkLen, rtpPacket, 12, FRAME_SAMPLES);
                            }
                            leg.writeRtpHeader(rtpPacket, pt, leg.outSeq, leg.outTimestamp, leg.outSsrc, false);
                            leg.outSeq = (leg.outSeq + 1) & 0xffff;
                            leg.outTimestamp += FRAME_SAMPLES;
                        }

                        leg.sendRtpPacket(rtpPacket, rtpPacket.length);

                        nextTick += FRAME_NS;
                        long remainingNs = nextTick - System.nanoTime();
                        if (remainingNs > 500_000L) {
                            Thread.sleep(remainingNs / 1_000_000L, (int) (remainingNs % 1_000_000L));
                        } else if (remainingNs < -200_000_000L) {
                            nextTick = System.nanoTime();
                        }
                    }
                    if (!leg.promptPlaying) {
                        interrupted = true;
                    }
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (Exception e) {
                    Log.w(TAG, "Prompt playback error (" + promptName + "): " + e.getMessage());
                } finally {
                    leg.promptPlaying = false;
                    if (leg.promptThread == Thread.currentThread()) {
                        leg.promptThread = null;
                    }
                    if (!interrupted && leg.state == CallLeg.State.CONNECTED && onFinished != null) {
                        try { onFinished.run(); } catch (Exception ignored) {}
                    }
                }
            }
        }, "IVR-PROMPT-" + promptName);

        leg.promptThread = t;
        t.start();
    }

    public static void stop(CallLeg leg) {
        if (leg == null) return;
        leg.promptPlaying = false;
        Thread t = leg.promptThread;
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
            leg.promptThread = null;
        }
    }

    // [ServerMode] Synthesize standard 440Hz+480Hz ringback cadence (1s ON, 2s silence) over RTP
    public static void playRingbackLoop(final CallLeg leg) {
        if (leg == null || leg.state != CallLeg.State.CONNECTED) return;
        stop(leg);
        leg.promptPlaying = true;

        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] rtpPacket = new byte[12 + FRAME_SAMPLES];
                    byte[] pcm = new byte[FRAME_PCM_BYTES];
                    long nextTick = System.nanoTime();
                    int frameIndex = 0;

                    while (leg.promptPlaying &&
                           leg.state == CallLeg.State.CONNECTED &&
                           leg.rtpSocket != null &&
                           !leg.rtpSocket.isClosed()) {

                        int cyclePos = frameIndex % 150; // 150 * 20ms = 3.0s cycle
                        boolean toneOn = cyclePos < 50;  // 1.0s tone ON, 2.0s silence

                        if (toneOn) {
                            for (int i = 0; i < FRAME_SAMPLES; i++) {
                                int sampleIdx = (cyclePos * FRAME_SAMPLES) + i;
                                double tSec = sampleIdx / 8000.0;
                                double val = 3600.0 * (Math.sin(2.0 * Math.PI * 440.0 * tSec)
                                        + Math.sin(2.0 * Math.PI * 480.0 * tSec));
                                short s = (short) Math.max(-32767, Math.min(32767, (int) val));
                                pcm[i * 2] = (byte) (s & 0xff);
                                pcm[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
                            }
                        } else {
                            java.util.Arrays.fill(pcm, (byte) 0);
                        }

                        int pt = leg.negotiatedPayloadType;
                        synchronized (leg.txLock) {
                            if (pt == AudioCodecUtil.PT_PCMA) {
                                AudioCodecUtil.pcm16ToPcma(pcm, FRAME_PCM_BYTES, rtpPacket, 12, FRAME_SAMPLES);
                            } else {
                                AudioCodecUtil.pcm16ToPcmu(pcm, FRAME_PCM_BYTES, rtpPacket, 12, FRAME_SAMPLES);
                            }
                            leg.writeRtpHeader(rtpPacket, pt, leg.outSeq, leg.outTimestamp, leg.outSsrc, false);
                            leg.outSeq = (leg.outSeq + 1) & 0xffff;
                            leg.outTimestamp += FRAME_SAMPLES;
                        }
                        leg.sendRtpPacket(rtpPacket, rtpPacket.length);

                        frameIndex++;
                        nextTick += FRAME_NS;
                        long remainingNs = nextTick - System.nanoTime();
                        if (remainingNs > 500_000L) {
                            Thread.sleep(remainingNs / 1_000_000L, (int) (remainingNs % 1_000_000L));
                        } else if (remainingNs < -200_000_000L) {
                            nextTick = System.nanoTime();
                        }
                    }
                } catch (InterruptedException ignored) {
                } catch (Exception e) {
                    Log.w(TAG, "Ringback error: " + e.getMessage());
                } finally {
                    leg.promptPlaying = false;
                    if (leg.promptThread == Thread.currentThread()) {
                        leg.promptThread = null;
                    }
                }
            }
        }, "IVR-RINGBACK-" + leg.legId);

        leg.promptThread = t;
        t.start();
    }

    private static byte[] loadPromptPcm(Context context, String promptName) {
        String fileName = promptName.endsWith(".wav") ? promptName : (promptName + ".wav");

        // 1. Check user-replaceable external folder first: /Android/data/<pkg>/files/prompts/<name>.wav
        try {
            File extDir = context.getExternalFilesDir(null);
            if (extDir != null) {
                File overrideFile = new File(new File(extDir, "prompts"), fileName);
                if (overrideFile.exists() && overrideFile.isFile() && overrideFile.length() > 44) {
                    try (InputStream in = new FileInputStream(overrideFile)) {
                        byte[] pcm = extractWavDataChunk(readAll(in));
                        if (pcm != null && pcm.length > 0) return pcm;
                    }
                }
            }
        } catch (Exception ignored) {}

        // 2. Fallback to bundled APK assets: assets/prompts/<name>.wav
        try (InputStream in = context.getAssets().open("prompts/" + fileName)) {
            return extractWavDataChunk(readAll(in));
        } catch (Exception e) {
            Log.e(TAG, "Missing asset prompt prompts/" + fileName, e);
            return null;
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    // Parses RIFF WAVE chunks cleanly to locate the "data" chunk (handles both 44-byte and extended headers)
    private static byte[] extractWavDataChunk(byte[] wav) {
        if (wav == null || wav.length < 44) return null;
        if (wav[0] == 'R' && wav[1] == 'I' && wav[2] == 'F' && wav[3] == 'F') {
            int pos = 12;
            while (pos + 8 <= wav.length) {
                String chunkId = new String(wav, pos, 4);
                int chunkSize = (wav[pos + 4] & 0xff)
                        | ((wav[pos + 5] & 0xff) << 8)
                        | ((wav[pos + 6] & 0xff) << 16)
                        | ((wav[pos + 7] & 0xff) << 24);
                pos += 8;
                if ("data".equals(chunkId)) {
                    int len = Math.min(Math.max(0, chunkSize), wav.length - pos);
                    byte[] pcm = new byte[len];
                    System.arraycopy(wav, pos, pcm, 0, len);
                    return pcm;
                }
                pos += Math.max(0, chunkSize);
                if ((chunkSize & 1) == 1) pos++;
            }
        }
        // Fallback: skip standard 44-byte header
        int len = wav.length - 44;
        byte[] pcm = new byte[len];
        System.arraycopy(wav, 44, pcm, 0, len);
        return pcm;
    }

    private WavPromptPlayer() {}
}
