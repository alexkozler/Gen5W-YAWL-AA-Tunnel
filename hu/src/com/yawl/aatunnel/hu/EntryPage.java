package com.yawl.aatunnel.hu;

import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.yawl.aatunnel.Settings;

/** A network override editor with the same in-car keypad and buttons as YAWL EV. */
final class EntryPage extends Page {
    private final boolean ports;
    private String text;
    private boolean fresh = true;
    private TextView value;
    private Btn save;

    EntryPage(MainActivity a, SettingsPage from, boolean ports, String current) {
        super(a);
        parent = from;
        this.ports = ports;
        text = current.replaceAll("\\s+", "");
    }

    @Override String name() { return ports ? "Projection TCP ports" : "Phone Wi-Fi address"; }

    @Override View make() {
        View v = LayoutInflater.from(a).inflate(R.layout.number, null);
        ((TextView) v.findViewById(R.id.number_note)).setText(ports
                ? "Enter up to eight projection TCP ports, separated by commas."
                : "Enter the phone's IPv4 address on the Android Auto Wi-Fi network.");
        ((TextView) v.findViewById(R.id.number_range)).setText(ports ? "Each port must be between 1 and 65535." : "Leave empty to detect the phone automatically.");
        value = (TextView) v.findViewById(R.id.number_value);
        LinearLayout left = (LinearLayout) v.findViewById(R.id.number_left);
        save = button(left, "Save", () -> save(normalized())).look(Btn.MAIN);
        button(left, ports ? "Restore default ports" : "Detect automatically",
                () -> save(ports ? SettingsPage.DEFAULT_PORTS : ""));
        LinearLayout keys = (LinearLayout) v.findViewById(R.id.number_keys);
        String separator = ports ? "," : ".";
        String[] labels = {"7", "8", "9", "4", "5", "6", "1", "2", "3", separator, "0", "Delete"};
        LinearLayout row = null;
        for (int i = 0; i < labels.length; i++) {
            if (i % 3 == 0) {
                row = new LinearLayout(a);
                keys.addView(row, new LinearLayout.LayoutParams(-1, Ui.dp(a, 66)));
            }
            final String key = labels[i];
            Btn b = Ui.tool(row, key, clicked -> press(key));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(a, 60), 1);
            int gap = Ui.dp(a, 3);
            lp.setMargins(gap, gap, gap, gap);
            b.setLayoutParams(lp);
            b.setPadding(0, 0, 0, 0);
            b.setTextSize(key.equals("Delete") ? 19 : 26);
        }
        updateValue();
        return v;
    }

    private Btn button(LinearLayout left, String text, Runnable action) {
        Btn b = Ui.tool(left, text, v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(a, 50));
        lp.topMargin = Ui.dp(a, 8);
        b.setLayoutParams(lp);
        return b;
    }

    private void press(String key) {
        if (key.equals("Delete")) {
            if (!text.isEmpty()) text = text.substring(0, text.length() - 1);
        } else {
            if (fresh) text = "";
            if (text.length() < (ports ? 47 : 15)) text += key;
        }
        fresh = false;
        updateValue();
    }

    private String normalized() {
        try { return ports ? SettingsPage.normalizePorts(text) : SettingsPage.normalizeHost(text); }
        catch (IllegalArgumentException error) { return null; }
    }

    private void updateValue() {
        value.setText(text.isEmpty() ? "—" : ports ? text.replace(",", ", ") : text);
        value.setTextColor(a.getResources().getColor(text.isEmpty() ? R.color.dim : R.color.ink));
        save.usable(normalized() != null);
    }

    private void save(String result) {
        if (result == null) return;
        if (Settings.get(a).getBoolean(Settings.ENABLED, false)) {
            a.note(this, "Disable the link before changing its settings.");
            return;
        }
        if (Settings.get(a).edit().putString(ports ? Settings.PORTS : Settings.HOST, result).commit()) {
            a.back(this);
        } else {
            a.note(this, "Could not save the setting.");
        }
    }
}
