package com.yawl.aatunnel.hu;

import android.content.Context;
import android.graphics.drawable.InsetDrawable;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;

/** Small helpers, as the NEMESIS Manager's. */
final class Ui {
	private Ui() {
	}

	static int dp(Context c, int v) {
		return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
	}

	/** The round close button, size dp across, in the middle of v, which takes the tap. */
	static void closeButton(ImageView v, int size) {
		Context c = v.getContext();
		int in = (v.getLayoutParams().width - dp(c, size)) / 2;
		v.setBackgroundDrawable(new InsetDrawable(Look.close(c), in));
		v.setPadding(0, 0, 0, 0);
		v.setImageDrawable(new Glyph(c, Glyph.CLOSE, 26, c.getResources().getColor(R.color.ink), 2.6f));
	}

	/** A button beside the page's title. */
	static Btn tool(LinearLayout bar, CharSequence text, View.OnClickListener click) {
		Btn b = (Btn) LayoutInflater.from(bar.getContext()).inflate(R.layout.tool, bar, false);
		b.setText(text);
		b.setOnClickListener(click);
		bar.addView(b);
		return b;
	}

	/** A colour resource for good, warn and risk; 0, the usual one, for anything else. */
	static int tone(String tone) {
		return tone.equals("good") ? R.color.good : tone.equals("warn") ? R.color.warn : tone.equals("risk") ? R.color.risk : 0;
	}

	static String versionName(Context c) {
		try {
			String name = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
			if (name != null) return name;
		} catch (Exception e) {
			// shown without
		}
		return "";
	}
}
