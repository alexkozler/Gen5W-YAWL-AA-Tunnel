package com.yawl.aatunnel.hu;

import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;

/**
 * One section of the app, or a page opened from one (parent): its view is made once, then filled again when it
 * comes on the screen and when the service says that something changed.
 */
abstract class Page {
	final MainActivity a;
	/** The section this page was opened from; null for a section. */
	Page parent;
	/** A list's rows, and what stands there while it has none (list()). */
	Rows rows;
	Wait empty;
	private View view;

	Page(MainActivity a) {
		this.a = a;
	}

	abstract String name();

	abstract View make();

	/** Buttons beside the page's title. */
	void tools(LinearLayout bar) {
	}

	/** Shows what is true now. */
	void refresh() {
	}

	/** On the screen from now on. */
	void shown() {
	}

	/** Off the screen: nothing of the page runs any more. */
	void hidden() {
	}

	final View view() {
		if (view == null) view = make();
		return view;
	}

	/** A page that is a list of rows, with the ring over "Loading…" until it has some. */
	View list() {
		View v = LayoutInflater.from(a).inflate(R.layout.list, null);
		rows(v);
		empty = (Wait) v.findViewById(R.id.empty);
		((RowList) v.findViewById(R.id.list)).setEmptyView(empty);
		return v;
	}

	/** rows, onto the RowList of v. */
	void rows(View v) {
		rows = new Rows(a);
		((RowList) v.findViewById(R.id.list)).fill(rows);
	}
}
