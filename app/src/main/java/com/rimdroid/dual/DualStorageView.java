// SPDX-License-Identifier: GPL-3.0-or-later
package com.rimdroid.dual;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The storage settings of a selected stockpile, shelf ... (the game's Storage tab): priority, hit
 * points, quality, and the tree of what may be stored, one category at a time: a tap on a box
 * allows or forbids, a tap on a category's name opens it, the path above goes back up.
 * Reads the bridge's "store" state, sends "store" commands.
 */
final class DualStorageView extends LinearLayout {
    private static final int BUTTON = 0xFF2C323C, ACTIVE = 0xFF3D6FB6, TEXT = 0xFFE8E8E8, DIM = 0xFF9AA0A8,
            ON = 0xFF2E7D4F, PARTIAL = 0xFF7D6A2E, OFF = 0xFF23272E, ROW = 0xFF262B33;

    private final DualUiClient client;
    private final LinearLayout priRow, rangeBox, pathRow, rows, itemsPage, settingsPage, tabRow;
    private final ScrollView rowScroll;
    private boolean settingsTab;   // false: what may be stored (Items); true: priority, hit points, quality
    private String lastHead, lastRows, lastPath;
    private boolean dragging;     // a slider in use: no rebuild under the finger

    DualStorageView(Context context, DualUiClient client) {
        super(context);
        this.client = client;
        setOrientation(HORIZONTAL);   // the tabs in a column on the left, as the Architect's categories
        setPadding(dp(6), dp(6), dp(6), dp(6));

        // Two tabs: Items (the tree) and Settings (priority, hit points, quality).
        tabRow = new LinearLayout(context);
        tabRow.setOrientation(VERTICAL);
        addView(tabRow, new LayoutParams(dp(100), ViewGroup.LayoutParams.MATCH_PARENT));
        for (int i = 0; i < 2; i++) {
            final boolean settings = i == 1;
            TextView b = button(settings ? "Settings" : "Items", 14);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setPadding(dp(10), 0, dp(6), 0);
            b.setOnClickListener(v -> { settingsTab = settings; showTab(); });
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
            lp.bottomMargin = dp(4);
            tabRow.addView(b, lp);
        }
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        LayoutParams clp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        clp.leftMargin = dp(6);
        addView(content, clp);

        settingsPage = new LinearLayout(context);
        settingsPage.setOrientation(VERTICAL);
        ScrollView settingsScroll = new ScrollView(context);
        settingsScroll.addView(settingsPage);
        content.addView(settingsScroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        TextView priTitle = text("Priority", 14, DIM);
        settingsPage.addView(priTitle);
        priRow = new LinearLayout(context);
        settingsPage.addView(priRow, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
        rangeBox = new LinearLayout(context);
        rangeBox.setOrientation(VERTICAL);
        LayoutParams rbl = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rbl.topMargin = dp(10);
        settingsPage.addView(rangeBox, rbl);

        itemsPage = new LinearLayout(context);
        itemsPage.setOrientation(VERTICAL);
        content.addView(itemsPage, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // The way down the tree, then Allow all / Clear all.
        LinearLayout bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        HorizontalScrollView pathScroll = new HorizontalScrollView(context);
        pathScroll.setHorizontalScrollBarEnabled(false);
        pathRow = new LinearLayout(context);
        pathRow.setGravity(Gravity.CENTER_VERTICAL);
        pathScroll.addView(pathRow);
        bar.addView(pathScroll, new LayoutParams(0, dp(40), 1f));
        TextView all = button("Allow all", 13);
        all.setOnClickListener(v -> send("all", null, null));
        bar.addView(all, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        TextView none = button("Clear all", 13);
        none.setOnClickListener(v -> send("none", null, null));
        LayoutParams nlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        nlp.leftMargin = dp(4);
        bar.addView(none, nlp);
        itemsPage.addView(bar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rowScroll = new ScrollView(context);
        rows = new LinearLayout(context);
        rows.setOrientation(VERTICAL);
        rowScroll.addView(rows);
        LayoutParams rlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        rlp.topMargin = dp(4);
        itemsPage.addView(rowScroll, rlp);
        showTab();
    }

    private void showTab() {
        itemsPage.setVisibility(settingsTab ? GONE : VISIBLE);
        ((View) settingsPage.getParent()).setVisibility(settingsTab ? VISIBLE : GONE);
        for (int i = 0; i < tabRow.getChildCount(); i++)
            tabRow.getChildAt(i).setBackground(rounded((i == 1) == settingsTab ? ACTIVE : BUTTON, dp(6)));
    }

    void render(JSONObject store) {
        if (store == null || dragging) return;
        String head = store.optInt("pri") + "|" + store.optJSONArray("pris") + "|" + store.optJSONArray("hp") + "|" + store.optJSONArray("q");
        if (!head.equals(lastHead)) { lastHead = head; renderHead(store); }
        JSONArray path = store.optJSONArray("path");
        String pathKey = String.valueOf(path);
        if (!pathKey.equals(lastPath)) { lastPath = pathKey; renderPath(path); rowScroll.scrollTo(0, 0); }
        JSONArray list = store.optJSONArray("rows");
        String rowsKey = String.valueOf(list);
        if (!rowsKey.equals(lastRows)) { lastRows = rowsKey; renderRows(list); }
    }

    /** Another selection: start fresh. */
    void reset() { lastHead = lastRows = lastPath = null; }

    private void renderHead(JSONObject store) {
        priRow.removeAllViews();
        JSONArray pris = store.optJSONArray("pris");
        int pri = store.optInt("pri", 2);
        if (pris != null) for (int i = 1; i < pris.length(); i++) {   // 0 is "Unstored"
            final int v = i;
            TextView b = button(pris.optString(i), 12);
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setBackground(rounded(i == pri ? ACTIVE : BUTTON, dp(6)));
            b.setOnClickListener(x -> sendInt("pri", "v", v));
            LayoutParams lp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 1) lp.leftMargin = dp(4);
            priRow.addView(b, lp);
        }

        rangeBox.removeAllViews();
        JSONArray hp = store.optJSONArray("hp");
        if (hp != null) {
            int a = Math.round((float) hp.optDouble(0, 0) * 20), b = Math.round((float) hp.optDouble(1, 1) * 20);
            rangeBox.addView(range("Hit points", 20, a, b, i -> (i * 5) + "%", (lo, hi) -> {
                JSONObject c = cmd("hp");
                try { c.put("min", lo / 20.0); c.put("max", hi / 20.0); } catch (JSONException ignored) {}
                client.sendCommand(c);
            }));
        }
        JSONArray q = store.optJSONArray("q");
        JSONArray qn = store.optJSONArray("qn");
        if (q != null) {
            rangeBox.addView(range("Quality", 6, q.optInt(0, 0), q.optInt(1, 6),
                    i -> qn != null ? qn.optString(i, String.valueOf(i)) : String.valueOf(i), (lo, hi) -> {
                        JSONObject c = cmd("q");
                        try { c.put("min", lo); c.put("max", hi); } catch (JSONException ignored) {}
                        client.sendCommand(c);
                    }));
        }
    }

    interface Fmt { String of(int i); }
    interface OnRange { void set(int lo, int hi); }

    /** A range as two sliders (from, to) and its text: "Hit points  25% – 100%". */
    private View range(String title, int max, int lo, int hi, Fmt fmt, OnRange done) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(VERTICAL);
        box.setPadding(0, dp(6), 0, dp(6));
        TextView label = text("", 14, TEXT);
        label.setSingleLine(true);
        box.addView(label);
        SeekBar from = new SeekBar(getContext()), to = new SeekBar(getContext());
        from.setMax(max); to.setMax(max);
        from.setProgress(lo); to.setProgress(hi);
        Runnable show = () -> label.setText(title + "  " + fmt.of(from.getProgress()) + " – " + fmt.of(to.getProgress()));
        show.run();
        SeekBar.OnSeekBarChangeListener l = new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (!user) return;
                if (s == from && p > to.getProgress()) to.setProgress(p);
                if (s == to && p < from.getProgress()) from.setProgress(p);
                show.run();
            }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                done.set(from.getProgress(), to.getProgress());
            }
        };
        from.setOnSeekBarChangeListener(l);
        to.setOnSeekBarChangeListener(l);
        box.addView(sliderRow("From", from));
        box.addView(sliderRow("To", to));
        return box;
    }

    private View sliderRow(String name, SeekBar bar) {
        LinearLayout r = new LinearLayout(getContext());
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(name, 13, DIM);
        r.addView(t, new LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(bar, new LayoutParams(0, dp(40), 1f));
        return r;
    }

    private void renderPath(JSONArray path) {
        pathRow.removeAllViews();
        pathRow.addView(crumb("All", null, path == null || path.length() == 0));
        if (path != null) for (int i = 0; i < path.length(); i++) {
            JSONObject p = path.optJSONObject(i);
            if (p == null) continue;
            TextView sep = text("›", 15, DIM);
            sep.setPadding(dp(4), 0, dp(4), 0);
            pathRow.addView(sep);
            pathRow.addView(crumb(p.optString("l"), p.optString("k"), i == path.length() - 1));
        }
    }

    private TextView crumb(String label, String key, boolean here) {
        TextView b = button(label, 13);
        b.setSingleLine(true);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setBackground(rounded(here ? ACTIVE : BUTTON, dp(6)));
        b.setOnClickListener(v -> send("open", key, null));
        b.setLayoutParams(new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
        return b;
    }

    private void renderRows(JSONArray list) {
        rows.removeAllViews();
        if (list == null || list.length() == 0) {
            TextView t = text("Nothing to store here.", 14, DIM);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(20), 0, dp(20));
            rows.addView(t);
            return;
        }
        // Two entries a line: the list half as long.
        LinearLayout line = null;
        for (int i = 0; i < list.length(); i++) {
            JSONObject r = list.optJSONObject(i);
            if (r == null) continue;
            if (line == null || line.getChildCount() == 2) {
                line = new LinearLayout(getContext());
                LayoutParams ll = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ll.bottomMargin = dp(4);
                rows.addView(line, ll);
            }
            View cell = row(r);
            LayoutParams cl = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (line.getChildCount() == 1) cl.leftMargin = dp(4);
            line.addView(cell, cl);
        }
        if (line != null && line.getChildCount() == 1) line.addView(new View(getContext()), new LayoutParams(0, 1, 1f));
    }

    /** One entry: its box (allow / forbid) and its name; a category's name opens it. */
    private View row(JSONObject r) {
        final String t = r.optString("t"), k = r.optString("k");
        int st = r.optInt("st");
        boolean cat = "c".equals(t);
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(rounded(ROW, dp(6)));

        TextView box = text(st == 2 ? "✓" : st == 1 ? "–" : "", 18, TEXT);
        box.setGravity(Gravity.CENTER);
        box.setBackground(rounded(st == 2 ? ON : st == 1 ? PARTIAL : OFF, dp(6)));
        box.setOnClickListener(v -> send("toggle", k, t));
        LayoutParams bl = new LayoutParams(dp(42), dp(42));
        bl.setMargins(dp(3), dp(3), dp(6), dp(3));
        row.addView(box, bl);

        TextView label = text(r.optString("l"), 14, "s".equals(t) ? DIM : TEXT);
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(label, new LayoutParams(0, dp(48), 1f));
        if (cat) {
            TextView open = text("›", 22, DIM);
            open.setGravity(Gravity.CENTER);
            row.addView(open, new LayoutParams(dp(28), dp(48)));
            View.OnClickListener go = v -> send("open", k, null);
            label.setOnClickListener(go);
            open.setOnClickListener(go);
        } else {
            label.setOnClickListener(v -> send("toggle", k, t));
        }
        return row;
    }

    private JSONObject cmd(String a) {
        JSONObject c = DualUiClient.obj("c", "store");
        try { c.put("a", a); } catch (JSONException ignored) {}
        return c;
    }

    private void send(String a, String k, String t) {
        JSONObject c = cmd(a);
        try {
            c.put("k", k != null ? k : JSONObject.NULL);
            if (t != null) c.put("t", t);
        } catch (JSONException ignored) {}
        client.sendCommand(c);
    }

    private void sendInt(String a, String key, int v) {
        JSONObject c = cmd(a);
        try { c.put(key, v); } catch (JSONException ignored) {}
        client.sendCommand(c);
    }

    private TextView button(String label, int sp) {
        TextView b = text(label, sp, TEXT);
        b.setGravity(Gravity.CENTER);
        b.setBackground(rounded(BUTTON, dp(6)));
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        b.setClickable(true);
        return b;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private static GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
