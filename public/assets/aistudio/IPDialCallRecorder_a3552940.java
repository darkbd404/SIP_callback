package com.my.salam.caller;

import android.content.Context;
import android.media.MediaRecorder;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;

public final class IPDialCallRecorder {
    private static MediaRecorder recorder;
    private static File currentFile;

    public static boolean isEnabled(Context c) {
        return IPDialFeatureStore.isAutoRecord(c);
    }

    public static synchronized File startMicrophoneFallback(Context c, String callerLabel) throws Exception {
        stop();
        File dir = new File(c.getExternalFilesDir(null), "SIPRecordings");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new Exception("Unable to create recording directory");
        }

        String safe = callerLabel == null ? "Unknown" : callerLabel.trim();
        safe = safe.replaceAll("[^a-zA-Z0-9+_-]", "_");
        if (safe.length() == 0) safe = "Unknown";

        currentFile = new File(dir, "SIP_" + safe + "_" + System.currentTimeMillis() + ".m4a");

        recorder = new MediaRecorder();
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
        recorder.setAudioEncodingBitRate(128000);
        recorder.setAudioSamplingRate(44100);
        recorder.setOutputFile(currentFile.getAbsolutePath());
        recorder.prepare();
        recorder.start();
        return currentFile;
    }

    public static synchronized void stop() {
        try {
            if (recorder != null) {
                try { recorder.stop(); } catch (Exception ignored) {}
                try { recorder.reset(); } catch (Exception ignored) {}
                try { recorder.release(); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        recorder = null;
        currentFile = null;
    }

    public static synchronized ArrayList<File> list(Context c) {
        ArrayList<File> out = new ArrayList<File>();
        File dir = new File(c.getExternalFilesDir(null), "SIPRecordings");
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase().endsWith(".m4a")) out.add(f);
        }
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        return out;
    }

    private IPDialCallRecorder() {}
}
