package com.nemesis.internet;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Compact layouts using the Nemesis 1.18 day/night palette and beveled controls. */
public final class Ui {
    private final Context context;
    private final boolean light;
    public final int bg, ink, sub, accent, good, edge, card, rail;

    public Ui(Context context) {
        this.context = context;
        light = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_NO;
        bg = color("12181a", "f3f5f6"); ink = color("ffffff", "172022");
        sub = color("8d9a9f", "56656a"); accent = color("0abddb", "00849f");
        good = color("72d98b", "1d7f45"); edge = color("253034", "d0d8db");
        card = color("1f272b", "ffffff"); rail = color("0d1214", "e2e7e9");
    }

    private int color(String dark, String day) { return Color.parseColor("#" + (light ? day : dark)); }
    public int dp(float n) { return Math.round(n * context.getResources().getDisplayMetrics().density); }

    public GradientDrawable shape(int top, int bottom, int border, int radius) {
        GradientDrawable shape = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {top, bottom});
        shape.setCornerRadius(dp(radius));
        shape.setStroke(dp(1), border);
        return shape;
    }

    public LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    public LinearLayout header(String name) {
        LinearLayout header = column();
        header.setPadding(dp(20), dp(13), dp(20), dp(12));
        header.setBackground(shape(color("1d2326", "ffffff"), color("14191b", "e6ebed"), edge, 0));
        TextView brand = text("NEMESIS", 13, accent, true);
        header.addView(brand);
        TextView title = text(name, 25, ink, true);
        header.addView(title);
        return header;
    }

    public LinearLayout compactHeader(String name) {
        LinearLayout header = column();
        header.setPadding(dp(16), dp(6), dp(16), dp(6));
        header.setBackground(shape(color("1d2326", "ffffff"), color("14191b", "e6ebed"), edge, 0));
        TextView title = text(name, 20, ink, true);
        title.setSingleLine(true);
        header.addView(title);
        return header;
    }

    public TextView text(String value, int size, int color, boolean bold) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextColor(color);
        text.setTextSize(size);
        text.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return text;
    }

    public LinearLayout panel(String label) {
        LinearLayout panel = column();
        panel.setPadding(dp(18), dp(16), dp(18), dp(17));
        panel.setBackground(shape(card, color("182023", "f7f9f9"), color("2b363a", "d3dadd"), 6));
        panel.addView(text(label, 15, accent, true));
        gap(panel, 12);
        return panel;
    }

    public EditText field(String hint, String value, int inputType) {
        EditText field = new EditText(context);
        field.setSingleLine(true);
        field.setTextSize(19);
        field.setTextColor(ink);
        field.setHintTextColor(sub);
        field.setHint(hint);
        field.setText(value);
        field.setInputType(inputType);
        field.setPadding(dp(12), dp(10), dp(12), dp(10));
        field.setBackground(shape(color("0b1012", "ffffff"), color("0b1012", "ffffff"), color("617177", "8d9ea5"), 4));
        return field;
    }

    public Button button(String text, boolean primary) {
        Button button = new Button(context);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(17);
        button.setTextColor(new ColorStateList(new int[][] {new int[] {-android.R.attr.state_enabled}, new int[0]},
                new int[] {sub, primary ? color("08232a", "ffffff") : ink}));
        button.setMinHeight(dp(50));
        button.setPadding(dp(15), dp(8), dp(15), dp(8));
        StateListDrawable state = new StateListDrawable();
        state.addState(new int[] {-android.R.attr.state_enabled}, shape(rail, rail, edge, 5));
        state.addState(new int[] {android.R.attr.state_pressed}, shape(sub, sub, edge, 5));
        state.addState(new int[0], primary ? shape(color("23cee6", "0098b2"), accent, accent, 5)
                : shape(color("2e3538", "ffffff"), color("1d2225", "e4e9eb"), color("080b0c", "b3c0c5"), 5));
        button.setBackground(state);
        return button;
    }

    public void gap(LinearLayout parent, int height) {
        parent.addView(new View(context), new LinearLayout.LayoutParams(1, dp(height)));
    }

    public void actions(LinearLayout parent, Button first, Button second) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, dp(50), 1);
        left.rightMargin = dp(9);
        row.addView(first, left);
        row.addView(second, new LinearLayout.LayoutParams(0, dp(50), 1));
        parent.addView(row);
    }

    public static void updateText(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }
}
