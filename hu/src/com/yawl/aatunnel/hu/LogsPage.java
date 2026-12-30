package com.yawl.aatunnel.hu;

import android.os.FileObserver;
import android.os.Handler;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;

/** The service log in the YAWL log viewer, with the existing diagnostic USB export. */
final class LogsPage extends Page {
    private final Handler handler = new Handler();
    private ArrayAdapter<String> lines;
    private ListView log;
    private Wait wait;
    private Btn copy;
    private boolean copying;
    private long lastModified = -1, lastLength = -1;
    private FileObserver watch;
    private final Runnable changed = this::refresh;

    LogsPage(MainActivity a) { super(a); }
    @Override String name() { return "Logs"; }

    @Override View make() {
        View v = LayoutInflater.from(a).inflate(R.layout.logs, null);
        lines = new ArrayAdapter<String>(a, R.layout.log_line, new ArrayList<String>());
        log = (ListView) v.findViewById(R.id.log_lines);
        log.setAdapter(lines);
        wait = (Wait) v.findViewById(R.id.log_wait);
        log.setEmptyView(wait);
        return v;
    }

    @Override void tools(LinearLayout bar) {
        copy = Ui.tool(bar, "", v -> copy());
        showCopy(false);
    }

    private void showCopy(boolean done) {
        copy.usable(!copying);
        copy.setText(Glyph.text(a, done ? Glyph.CHECK : Glyph.USB, 22,
                copying ? "Copying…" : done ? "Copied" : "Copy to USB"));
    }

    private void copy() {
        if (copying) return;
        copying = true;
        showCopy(false);
        new Thread(() -> {
            String result = MainActivity.command("root", "-c", "/system/bin/sh " + MainActivity.BASE + "/scripts/export.sh");
            handler.post(() -> {
                copying = false;
                boolean saved = result.startsWith("Saved ");
                showCopy(saved);
                a.note(this, result.isEmpty() ? "No reply from NEMESIS." : result);
                if (saved) handler.postDelayed(() -> { if (!copying) showCopy(false); }, 4000);
            });
        }, "yawl-export").start();
    }

    @Override void shown() {
        File log = new File(MainActivity.LOG);
        // The folder, as NEMESIS moves a full log away and starts a new one.
        watch = new FileObserver(log.getParent(), FileObserver.MODIFY | FileObserver.CREATE) {
            @Override public void onEvent(int event, String name) {
                if (!log.getName().equals(name)) return;
                handler.removeCallbacks(changed); // many lines at once are read once
                handler.post(changed);
            }
        };
        watch.startWatching();
    }

    @Override void hidden() {
        watch.stopWatching();
        handler.removeCallbacks(changed);
    }

    @Override void refresh() {
        File file = new File(MainActivity.LOG);
        long modified = file.lastModified(), length = file.length();
        if (modified == lastModified && length == lastLength) return;
        boolean follow = lastModified < 0 || log.getLastVisiblePosition() >= lines.getCount() - 1;
        lastModified = modified;
        lastLength = length;
        String contents = "";
        try (RandomAccessFile reader = new RandomAccessFile(file, "r")) {
            long offset = Math.max(0, reader.length() - 48000);
            reader.seek(offset);
            if (offset > 0) reader.readLine();
            byte[] data = new byte[(int) (reader.length() - reader.getFilePointer())];
            reader.readFully(data);
            contents = new String(data, "UTF-8").trim();
            wait.say("No service log entries yet.");
        } catch (Exception e) {
            wait.say("Service log unavailable: " + e.getMessage());
        }
        lines.setNotifyOnChange(false);
        lines.clear();
        if (!contents.isEmpty()) lines.addAll(Arrays.asList(contents.split("\\r?\\n")));
        lines.notifyDataSetChanged();
        if (follow && lines.getCount() > 0) log.setSelection(lines.getCount() - 1);
    }
}
