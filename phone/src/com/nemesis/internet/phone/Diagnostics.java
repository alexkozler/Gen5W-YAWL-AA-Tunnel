package com.nemesis.internet.phone;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Persistent bounded local log; no packet payloads or credentials are recorded. */
final class Diagnostics {
    private static final String TAG = "NemesisRelay";
    private static final long LIMIT = 512 * 1024;
    private Diagnostics() {}

    static synchronized void log(Context context, String message) {
        Log.i(TAG, message);
        File file = new File(context.getFilesDir(), "relay.log");
        if (file.length() >= LIMIT) {
            File previous = new File(context.getFilesDir(), "relay.log.1");
            if (previous.exists()) previous.delete();
            file.renameTo(previous);
        }
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write((stamp + " " + message + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) { Log.w(TAG, "Could not write diagnostic log", e); }
    }

    static synchronized String read(Context context) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try { export(context, out); } catch (IOException ignored) {}
        byte[] bytes = out.toByteArray();
        int offset = Math.max(0, bytes.length - 48000);
        return new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8);
    }

    static synchronized void export(Context context, OutputStream out) throws IOException {
        byte[] buffer = new byte[4096];
        for (String name : new String[] {"relay.log.1", "relay.log"}) {
            File file = new File(context.getFilesDir(), name);
            if (!file.isFile()) continue;
            try (FileInputStream in = new FileInputStream(file)) {
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
        }
    }
}
