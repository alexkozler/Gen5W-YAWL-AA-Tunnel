package com.yawl.aatunnel.hu;

import android.app.Activity;
import android.graphics.drawable.BitmapDrawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Collections;
import java.util.Map;

/** The YAWL head unit window, with the title bar, sections and page used by Wireless and EV. */
public final class MainActivity extends Activity {
    static final String BASE = "/data/nemesis/apps/yawl.aa.tunnel";
    static final String LOG = "/data/nemesis/logs/yawl.aa.tunnel/internet.log";
    private final Daemon daemon = new Daemon(this::state);
    /** What the service last said of the link. Empty: it is not running. */
    Map<String, String> state = Collections.emptyMap();
    private boolean resumed;
    private Page[] pages;
    private Page current;
    private LinearLayout rail, tools;
    private TextView title;
    private Btn back;
    private FrameLayout body;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.page);
        pages = new Page[] {new StatusPage(this), new SettingsPage(this), new LogsPage(this), new AboutPage(this)};
        bindBar();
        bindRail();
        View note = findViewById(R.id.note);
        note.setBackgroundDrawable(new Look.Glow(this, R.color.line));
        ImageView close = (ImageView) findViewById(R.id.note_close);
        Ui.closeButton(close, 42);
        close.setOnClickListener(v -> note(null));
        int selected = saved == null ? 0 : saved.getInt("page", 0);
        show(pages[Math.max(0, Math.min(pages.length - 1, selected))]);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        for (int i = 0; i < pages.length; i++) if (pages[i] == section(current)) out.putInt("page", i);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        daemon.open();
        current.shown();
        current.refresh();
    }

    @Override protected void onPause() {
        resumed = false;
        current.hidden();
        daemon.close();
        super.onPause();
    }

    private void state(Map<String, String> now) {
        state = now;
        current.refresh();
    }

    @Override public void onBackPressed() {
        if (current.parent != null) show(current.parent);
        else super.onBackPressed();
    }

    private void bindBar() {
        TextView brand = (TextView) findViewById(R.id.brand);
        brand.setText(R.string.app_name);
        BitmapDrawable icon = (BitmapDrawable) getResources().getDrawable(R.drawable.ic_link);
        icon.setMipMap(true);
        int side = getResources().getDimensionPixelSize(R.dimen.brand_icon);
        icon.setBounds(0, 0, side, side);
        brand.setCompoundDrawables(icon, null, null, null);
        brand.setOnClickListener(v -> show(pages[0]));
        back = (Btn) findViewById(R.id.btn_back);
        back.setText(Glyph.text(this, Glyph.BACK, 26, ""));
        back.setOnClickListener(v -> onBackPressed());
        title = (TextView) findViewById(R.id.title_bar_text);
        tools = (LinearLayout) findViewById(R.id.title_bar_tools);
        body = (FrameLayout) findViewById(R.id.page_body);
        ImageView close = (ImageView) findViewById(R.id.btn_close);
        Ui.closeButton(close, 46);
        close.setOnClickListener(v -> finish());
    }

    private void bindRail() {
        rail = (LinearLayout) findViewById(R.id.rail);
        for (final Page p : pages) {
            View item = LayoutInflater.from(this).inflate(R.layout.rail_item, rail, false);
            ((TextView) item.findViewById(R.id.rail_name)).setText(p.name());
            item.setBackgroundDrawable(new Look.Glow(this, 0));
            item.setOnClickListener(v -> show(p));
            rail.addView(item);
        }
    }

    void note(CharSequence text) {
        View bar = findViewById(R.id.note);
        ((Look.Glow) bar.getBackground()).banner(true);
        ((TextView) findViewById(R.id.note_text)).setText(text);
        bar.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    void note(Page owner, CharSequence text) {
        if (current == owner) note(text);
    }

    private static Page section(Page p) {
        return p.parent == null ? p : p.parent;
    }

    void open(Page p) { show(p); }

    void back(Page p) {
        if (current == p && p.parent != null) show(p.parent);
    }

    private void show(Page p) {
        if (current != null && section(current) != section(p)) note(null);
        if (current != null && resumed) current.hidden();
        current = p;
        for (int i = 0; i < pages.length; i++) {
            View item = rail.getChildAt(i);
            boolean selected = pages[i] == section(p);
            ((Look.Glow) item.getBackground()).on(selected);
            ((TextView) item.findViewById(R.id.rail_name)).setTextColor(getResources().getColor(selected ? R.color.ink : R.color.sub));
        }
        boolean child = p.parent != null;
        back.setVisibility(child ? View.VISIBLE : View.GONE);
        title.setText(p.name());
        tools.removeAllViews();
        p.tools(tools);
        boolean hasTools = tools.getChildCount() > 0;
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) title.getLayoutParams();
        lp.leftMargin = child ? Ui.dp(this, 12) : getResources().getDimensionPixelSize(R.dimen.page_pad);
        lp.width = hasTools ? ViewGroup.LayoutParams.WRAP_CONTENT : 0;
        lp.weight = hasTools ? 0 : 1;
        title.setLayoutParams(lp);
        tools.setVisibility(hasTools ? View.VISIBLE : View.GONE);
        body.removeAllViews();
        View page = p.view();
        if (page.getParent() != null) ((ViewGroup) page.getParent()).removeView(page);
        body.addView(page, new FrameLayout.LayoutParams(-1, -1));
        if (p.rows != null) p.rows.notifyDataSetChanged();
        if (resumed) p.shown();
        p.refresh();
    }

    static String command(String... args) {
        try {
            String[] cmd = new String[args.length + 1];
            cmd[0] = "/system/xbin/nemesis";
            System.arraycopy(args, 0, cmd, 1, args.length);
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            InputStream in = p.getInputStream();
            byte[] data = new byte[4096];
            int n;
            while ((n = in.read(data)) > 0) out.write(data, 0, n);
            in.close();
            int rc = p.waitFor();
            return (rc == 0 ? "" : "Exit " + rc + ": ") + out.toString("UTF-8").trim();
        } catch (Exception e) {
            return "Could not run NEMESIS: " + e.getMessage();
        }
    }
}
