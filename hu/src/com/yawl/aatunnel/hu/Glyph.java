package com.yawl.aatunnel.hu;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ReplacementSpan;

/**
 * The NEMESIS Manager's line icons, drawn on a 24x24 grid: sharp at any size and in any colour. As an image
 * (this class) or inside a text (text()), where an icon takes the text's own colour.
 *
 * A shape is a list of commands: M x y, L x y (more points may follow), Z closes, O cx cy r is a
 * circle, A cx cy r start sweep an arc in degrees, R left top right bottom a rectangle.
 */
final class Glyph extends Drawable {
	static final String BACK = "M 15 4.5 L 7.5 12 15 19.5";
	static final String MORE = "M 9.5 6 L 15.5 12 9.5 18";
	static final String CLOSE = "M 6.5 6.5 L 17.5 17.5 M 17.5 6.5 L 6.5 17.5";
	static final String CHECK = "M 5 12.5 L 9.5 17 19 7.5";
	static final String REFRESH = "A 12 12 7.5 0 315 M 19.5 4 L 19.5 8.5 15 8.5";
	static final String USB = "M 12 18.7 L 12 4.5 M 9.6 7 L 12 4.5 14.4 7 M 12 15.5 L 7.5 12.9 7.5 10.4"
			+ " M 12 12.5 L 16.5 9.9 16.5 8.1 O 12 20 1.3 R 6.4 8.2 8.6 10.4 O 16.5 7 1.1";

	private final Path path;
	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final int size;

	/** size in dp, of the whole grid. */
	Glyph(Context c, String shape, int size, int color, float stroke) {
		this.size = Ui.dp(c, size);
		path = parse(shape, this.size);
		pen(paint, stroke * this.size / 24);
		paint.setColor(color);
	}

	/** shape, size dp wide, before t; t may be "". */
	static CharSequence text(Context c, String shape, int size, CharSequence t) {
		return mix(c, shape, size, t, true);
	}

	/** The same, after t. */
	static CharSequence after(Context c, CharSequence t, String shape, int size) {
		return mix(c, shape, size, t, false);
	}

	private static CharSequence mix(Context c, String shape, int size, CharSequence t, boolean first) {
		// t may hold another icon already
		SpannableStringBuilder s = new SpannableStringBuilder(t).insert(first ? 0 : t.length(), "\u00a0");
		int at = first ? 0 : t.length();
		s.setSpan(new InText(c, shape, size, t.length() == 0 ? 0 : first ? 1 : -1), at, at + 1,
				Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		return s;
	}

	private static void pen(Paint p, float width) {
		p.setStrokeWidth(width);
		p.setStyle(Paint.Style.STROKE);
		p.setStrokeCap(Paint.Cap.ROUND);
		p.setStrokeJoin(Paint.Join.ROUND);
	}

	/** At its final size: KitKat's GPU path would blur one that the canvas scales up. */
	private static Path parse(String shape, int px) {
		Path p = new Path();
		String[] t = shape.split(" ");
		char cmd = 0;
		for (int i = 0; i < t.length; ) {
			if (Character.isLetter(t[i].charAt(0))) {
				cmd = t[i++].charAt(0);
				if (cmd == 'Z') {
					p.close();
					continue;
				}
			}
			float a = f(t[i++]), b = f(t[i++]);
			if (cmd == 'M') p.moveTo(a, b);
			else if (cmd == 'L') p.lineTo(a, b);
			else if (cmd == 'O') p.addCircle(a, b, f(t[i++]), Path.Direction.CW);
			else if (cmd == 'R') p.addRoundRect(new RectF(a, b, f(t[i++]), f(t[i++])), 1, 1, Path.Direction.CW);
			else if (cmd == 'A') {
				float r = f(t[i++]), start = f(t[i++]), sweep = f(t[i++]);
				p.addArc(new RectF(a - r, b - r, a + r, b + r), start, sweep);
			}
		}
		Matrix m = new Matrix();
		m.setScale(px / 24f, px / 24f);
		p.transform(m);
		return p;
	}

	private static float f(String s) {
		return Float.parseFloat(s);
	}

	void color(int c) {
		paint.setColor(c);
		invalidateSelf();
	}

	@Override
	public void draw(Canvas c) {
		Rect b = getBounds();
		c.save();
		c.translate(b.exactCenterX() - size / 2f, b.exactCenterY() - size / 2f);
		c.drawPath(path, paint);
		c.restore();
	}

	@Override
	public int getIntrinsicWidth() {
		return size;
	}

	@Override
	public int getIntrinsicHeight() {
		return size;
	}

	@Override
	public void setAlpha(int a) {
		paint.setAlpha(a);
	}

	@Override
	public void setColorFilter(ColorFilter f) {
		paint.setColorFilter(f);
	}

	@Override
	public int getOpacity() {
		return PixelFormat.TRANSLUCENT;
	}

	private static final class InText extends ReplacementSpan {
		private final Path path;
		private final int size, gap;
		/** 1: the text follows, -1: it comes first, 0: there is none. */
		private final int side;

		InText(Context c, String shape, int size, int side) {
			this.size = Ui.dp(c, size);
			path = parse(shape, this.size);
			this.side = side;
			gap = side == 0 ? 0 : Ui.dp(c, 8);
		}

		@Override
		public int getSize(Paint p, CharSequence t, int start, int end, Paint.FontMetricsInt fm) {
			if (fm != null) p.getFontMetricsInt(fm);
			return size + gap;
		}

		@Override
		public void draw(Canvas c, CharSequence t, int start, int end, float x, int top, int y, int bottom, Paint p) {
			Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
			pen(line, size / 12f);
			line.setColor(p.getColor());
			Paint.FontMetrics fm = p.getFontMetrics();
			c.save();
			c.translate(x + (side < 0 ? gap : 0), y + (fm.ascent + fm.descent) / 2 - size / 2f);
			c.drawPath(path, line);
			c.restore();
		}
	}
}
