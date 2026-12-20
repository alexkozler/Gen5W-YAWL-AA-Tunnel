package com.yawl.aatunnel.hu;

import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** The one list adapter of the app, as the NEMESIS Manager's: a list of Row. */
final class Rows extends BaseAdapter implements AdapterView.OnItemClickListener {
	/** A row whose summary wraps is laid out apart, so the two are not recycled into each other. */
	private static final int TALL = 3;

	private final Context c;
	private final LayoutInflater inf;
	private final int ink;
	private List<Row> rows = new ArrayList<Row>();
	private String looks = "";
	/** A finger is on the list (RowList). late: what is to be shown after it. */
	private boolean held;
	private List<Row> late;

	Rows(Context c) {
		this.c = c;
		inf = LayoutInflater.from(c);
		ink = color(R.color.ink);
	}

	/** Draws the list again, where it is scrolled, only when something in it looks different. */
	void show(List<Row> next) {
		if (held) {
			late = next;
			return;
		}
		StringBuilder sb = new StringBuilder();
		for (Row r : next) sb.append(r.looks());
		rows = next;
		if (sb.toString().equals(looks)) return;
		looks = sb.toString();
		notifyDataSetChanged();
	}

	void hold(boolean on) {
		held = on;
		if (on) return;
		List<Row> next = late;
		late = null;
		if (next != null) show(next);
	}

	/** What a tap does shows at once. */
	private void run(Runnable r) {
		hold(false);
		r.run();
	}

	public int getCount() {
		return rows.size();
	}

	public Object getItem(int pos) {
		return rows.get(pos);
	}

	public long getItemId(int pos) {
		return pos;
	}

	@Override
	public int getViewTypeCount() {
		return 4;
	}

	@Override
	public int getItemViewType(int pos) {
		Row r = rows.get(pos);
		return r.type == Row.ROW && r.tall ? TALL : r.type;
	}

	@Override
	public boolean areAllItemsEnabled() {
		return false;
	}

	@Override
	public boolean isEnabled(int pos) {
		return pos >= 0 && pos < rows.size() && rows.get(pos).tap != null;
	}

	public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
		if (isEnabled(pos)) run(rows.get(pos).tap);
	}

	private int color(int res) {
		return c.getResources().getColor(res);
	}

	public View getView(int pos, View convert, ViewGroup parent) {
		Row r = rows.get(pos);
		int kind = getItemViewType(pos);
		View v = convert != null ? convert : make(kind, parent);
		TextView title = text(v, R.id.row_title);
		title.setText(r.title);
		if (kind == Row.NOTE || kind == Row.HEAD) return v;
		TextView sum = text(v, R.id.row_summary);
		say(sum, r.summary);
		TextView value = text(v, R.id.row_value);
		say(value, r.value);
		sum.setTextColor(color(r.summaryColor == 0 ? R.color.sub : r.summaryColor));
		title.setTextColor(r.titleColor == 0 ? ink : color(r.titleColor));
		value.setTextColor(color(r.valueColor == 0 ? R.color.sub : r.valueColor));
		mark(v, R.id.row_box, r.box);
		mark(v, R.id.row_radio, r.radio);
		ImageView sign = (ImageView) v.findViewById(R.id.row_sign);
		sign.setVisibility(r.more ? View.VISIBLE : View.GONE);
		if (r.more) sign.setImageDrawable(new Glyph(c, Glyph.MORE, 26, color(R.color.dim), 2));
		return v;
	}

	private View make(int kind, ViewGroup parent) {
		int layout = kind == Row.HEAD ? R.layout.row_head : kind == Row.NOTE ? R.layout.row_note : R.layout.row;
		View v = inf.inflate(layout, parent, false);
		v.setBackgroundDrawable(new Look.Glow(c, R.color.line));
		if (kind == Row.HEAD || kind == Row.NOTE) return v;
		TextView sum = text(v, R.id.row_summary);
		if (kind == TALL) {
			int pad = Ui.dp(c, 5);
			v.setPadding(v.getPaddingLeft(), pad, v.getPaddingRight(), pad);
			sum.setLineSpacing(0, 1.12f);
		} else {
			sum.setSingleLine(true);
			sum.setEllipsize(TextUtils.TruncateAt.END);
		}
		return v;
	}

	private static TextView text(View v, int id) {
		return (TextView) v.findViewById(id);
	}

	private static void say(TextView t, CharSequence s) {
		t.setText(s);
		t.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
	}

	private static void mark(View v, int id, Boolean on) {
		Mark m = (Mark) v.findViewById(id);
		m.setVisibility(on == null ? View.GONE : View.VISIBLE);
		if (on != null) m.on(on);
	}
}
