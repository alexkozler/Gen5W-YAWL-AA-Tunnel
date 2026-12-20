package com.yawl.aatunnel.hu;

/** One line of a list (Rows): what it shows, and what a tap on it does. As the NEMESIS Manager's rows. */
final class Row {
	/** A row, a section's name, or a paragraph. */
	static final int ROW = 0, HEAD = 1, NOTE = 2;

	final int type;
	/** An id, for whoever made the row. */
	final String key;
	CharSequence title, summary;
	/** The summary may take several lines. */
	boolean tall;
	/** Small text on the right. Colours are resources, 0 the usual one. */
	CharSequence value = "";
	int titleColor, summaryColor, valueColor;
	/** A checkbox on the right, or the round mark of one choice of many on the left; null for none. */
	Boolean box, radio;
	/** The sign of a row that opens a page. */
	boolean more;
	Runnable tap;

	Row(int type, String key, CharSequence title, CharSequence summary) {
		this.type = type;
		this.key = key;
		this.title = title;
		this.summary = summary == null ? "" : summary;
	}

	static Row head(CharSequence title) {
		return new Row(HEAD, "", title, "");
	}

	static Row note(CharSequence text) {
		return new Row(NOTE, "", text, "");
	}

	/** A setting or a fact: as many lines as it needs. */
	static Row tall(CharSequence title, CharSequence summary) {
		Row r = new Row(ROW, "", title, summary);
		r.tall = true;
		return r;
	}

	Row value(CharSequence text, int color) {
		value = text;
		valueColor = color;
		return this;
	}

	Row box(boolean on) {
		box = on;
		return this;
	}

	Row tap(Runnable r) {
		tap = r;
		return this;
	}

	/** Opens a page. */
	Row more(Runnable r) {
		more = true;
		tap = r;
		return this;
	}

	/** All that shows, to tell whether a list has to be drawn again. */
	String looks() {
		StringBuilder sb = new StringBuilder();
		sb.append(type).append(title).append('|').append(summary).append('|').append(value).append('|').append(tall)
				.append(box).append(radio).append(more).append(tap == null).append(titleColor).append(summaryColor)
				.append(valueColor);
		return sb.append('\n').toString();
	}
}
