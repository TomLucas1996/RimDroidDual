// SPDX-License-Identifier: GPL-3.0-or-later
package com.rimdroid.dual;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The bills of a selected work table (the game's Bills tab): the list with repeat mode, count,
 * pause, order, details and delete; and a page of the table's recipes to add one from.
 * Reads the bridge's "bills" state, sends "bill" commands.
 */
final class DualBillsView extends LinearLayout {
    private static final int BUTTON = 0xFF2C323C, ACTIVE = 0xFF3D6FB6, TEXT = 0xFFE8E8E8, DIM = 0xFF9AA0A8,
            ROW = 0xFF262B33, PAUSED = 0xFF6B5A2A, DANGER = 0xFF7A3A33;

    private final DualUiClient client;
    private final DualPanelView.IconBinder icons;
    private final LinearLayout tabCol, list, recipes;
    private final ScrollView listScroll, recipeScroll;
    private final TextView note;
    private boolean addTab;
    private String lastList, lastRecipes;

    DualBillsView(Context context, DualUiClient client, DualPanelView.IconBinder icons) {
        super(context);
        this.client = client;
        this.icons = icons;
        setOrientation(HORIZONTAL);
        setPadding(dp(6), dp(6), dp(6), dp(6));

        tabCol = new LinearLayout(context);
        tabCol.setOrientation(VERTICAL);
        addView(tabCol, new LayoutParams(dp(100), ViewGroup.LayoutParams.MATCH_PARENT));
        for (int i = 0; i < 2; i++) {
            final boolean add = i == 1;
            TextView b = button(add ? "Add bill" : "Bills", 14);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setPadding(dp(10), 0, dp(6), 0);
            b.setOnClickListener(v -> { addTab = add; showTab(); });
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
            lp.bottomMargin = dp(4);
            tabCol.addView(b, lp);
        }
        note = text("", 12, DIM);
        note.setPadding(dp(4), dp(6), dp(4), 0);
        tabCol.addView(note);

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        LayoutParams clp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        clp.leftMargin = dp(6);
        addView(content, clp);

        listScroll = new ScrollView(context);
        list = new LinearLayout(context);
        list.setOrientation(VERTICAL);
        listScroll.addView(list);
        content.addView(listScroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        recipeScroll = new ScrollView(context);
        recipes = new LinearLayout(context);
        recipes.setOrientation(VERTICAL);
        recipeScroll.addView(recipes);
        content.addView(recipeScroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showTab();
    }

    /** Another table selected: back to its bill list. */
    void reset() {
        addTab = false;
        lastList = lastRecipes = null;
        listScroll.scrollTo(0, 0);
        recipeScroll.scrollTo(0, 0);
        showTab();
    }

    private void showTab() {
        listScroll.setVisibility(addTab ? GONE : VISIBLE);
        recipeScroll.setVisibility(addTab ? VISIBLE : GONE);
        for (int i = 0; i < 2; i++)
            tabCol.getChildAt(i).setBackground(rounded((i == 1) == addTab ? ACTIVE : BUTTON, dp(6)));
    }

    void render(JSONObject b) {
        if (b == null) return;
        int n = b.optInt("n"), max = b.optInt("max", 15);
        note.setText(n + " / " + max + " bills");
        JSONArray l = b.optJSONArray("list");
        String lk = l != null ? l.toString() : "";
        if (!lk.equals(lastList)) { lastList = lk; renderList(l); }
        JSONArray r = b.optJSONArray("recipes");
        String rk = (r != null ? r.toString() : "") + (n >= max);
        if (!rk.equals(lastRecipes)) { lastRecipes = rk; renderRecipes(r, n >= max); }
    }

    private void renderList(JSONArray l) {
        list.removeAllViews();
        if (l == null || l.length() == 0) {
            TextView t = text("No bills yet. Add one from \"Add bill\".", 14, DIM);
            t.setPadding(dp(6), dp(10), dp(6), dp(10));
            list.addView(t);
            return;
        }
        for (int i = 0; i < l.length(); i++) {
            JSONObject b = l.optJSONObject(i);
            if (b != null) list.addView(card(i, b, i == 0, i == l.length() - 1), withTop(i == 0 ? 0 : 6));
        }
    }

    private View card(final int i, JSONObject b, boolean first, boolean last) {
        boolean susp = b.optBoolean("susp");
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(VERTICAL);
        card.setPadding(dp(8), dp(6), dp(8), dp(8));
        card.setBackground(rounded(ROW, dp(6)));

        // Icon, name, status.
        LinearLayout head = new LinearLayout(getContext());
        head.setGravity(Gravity.CENTER_VERTICAL);
        if (b.has("ic") && icons != null) {
            ImageView iv = new ImageView(getContext());
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LayoutParams il = new LayoutParams(dp(30), dp(30));
            il.rightMargin = dp(8);
            head.addView(iv, il);
            icons.bind(iv, b.optInt("ic"), 0);
        }
        TextView name = text(b.optString("l"), 14, TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(name, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String st = susp ? "Suspended" : b.optString("st", "");
        if (!st.isEmpty()) {
            TextView s = text(st, 12, susp ? 0xFFE0B050 : DIM);
            head.addView(s);
        }
        card.addView(head);

        // Repeat mode and count.
        if (b.optBoolean("prod")) {
            String mode = b.optString("mode");
            LinearLayout rep = new LinearLayout(getContext());
            rep.setGravity(Gravity.CENTER_VERTICAL);
            TextView m = button(b.optString("modeL"), 13);
            m.setPadding(dp(10), 0, dp(10), 0);
            m.setOnClickListener(v -> send("mode", i, 0));
            rep.addView(m, new LayoutParams(0, dp(40), 1f));
            if (!"Forever".equals(mode)) {
                boolean target = "TargetCount".equals(mode);
                int v = target ? b.optInt("t") : b.optInt("c");
                String shown = target && b.has("info") ? b.optString("info") : String.valueOf(v);
                rep.addView(step("−", i, -1), sized(44, 4));
                TextView c = text(shown, 15, TEXT);
                c.setGravity(Gravity.CENTER);
                c.setTypeface(Typeface.DEFAULT_BOLD);
                rep.addView(c, sized(64, 4));
                rep.addView(step("+", i, 1), sized(44, 4));
                rep.addView(step("+10", i, 10), sized(52, 4));
            }
            card.addView(rep, withTop(6));
        }

        // Pause, order, details, delete.
        LinearLayout acts = new LinearLayout(getContext());
        TextView p = button(susp ? "Resume" : "Pause", 13);
        p.setBackground(rounded(susp ? PAUSED : BUTTON, dp(6)));
        p.setOnClickListener(v -> send("susp", i, 0));
        acts.addView(p, new LayoutParams(0, dp(40), 1f));
        TextView up = button("▲", 14);
        up.setOnClickListener(v -> send("up", i, 0));
        if (first) up.setAlpha(0.35f);
        acts.addView(up, sized(44, 4));
        TextView down = button("▼", 14);
        down.setOnClickListener(v -> send("down", i, 0));
        if (last) down.setAlpha(0.35f);
        acts.addView(down, sized(44, 4));
        TextView det = button("Details", 13);
        det.setPadding(dp(10), 0, dp(10), 0);
        det.setOnClickListener(v -> send("details", i, 0));
        LayoutParams dl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        dl.leftMargin = dp(4);
        acts.addView(det, dl);
        TextView del = button("✕", 15);
        del.setBackground(rounded(DANGER, dp(6)));
        del.setOnClickListener(v -> send("del", i, 0));
        acts.addView(del, sized(44, 4));
        card.addView(acts, withTop(6));
        return card;
    }

    private void renderRecipes(JSONArray r, boolean full) {
        recipes.removeAllViews();
        if (full) {
            TextView t = text("This table has the most bills it can take (15).", 13, DIM);
            t.setPadding(dp(6), dp(4), dp(6), dp(8));
            recipes.addView(t);
        }
        if (r == null || r.length() == 0) {
            TextView t = text("Nothing can be made here right now (research may unlock more).", 14, DIM);
            t.setPadding(dp(6), dp(10), dp(6), dp(10));
            recipes.addView(t);
            return;
        }
        LinearLayout row = null;
        for (int i = 0; i < r.length(); i++) {
            JSONObject o = r.optJSONObject(i);
            if (o == null) continue;
            if (i % 2 == 0) {
                row = new LinearLayout(getContext());
                recipes.addView(row, withTop(i == 0 ? 0 : 4));
            }
            final int idx = i;
            LinearLayout cell = new LinearLayout(getContext());
            cell.setGravity(Gravity.CENTER_VERTICAL);
            cell.setPadding(dp(6), dp(4), dp(6), dp(4));
            cell.setBackground(rounded(BUTTON, dp(6)));
            cell.setMinimumHeight(dp(46));
            if (o.has("ic") && icons != null) {
                ImageView iv = new ImageView(getContext());
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LayoutParams il = new LayoutParams(dp(30), dp(30));
                il.rightMargin = dp(6);
                cell.addView(iv, il);
                icons.bind(iv, o.optInt("ic"), 0);
            }
            TextView t = text(o.optString("l"), 13, TEXT);
            t.setMaxLines(2);
            cell.addView(t, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (full) cell.setAlpha(0.4f);
            else cell.setOnClickListener(v -> { send("add", idx, 0); addTab = false; showTab(); });
            LayoutParams lp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 2 == 1) lp.leftMargin = dp(4);
            row.addView(cell, lp);
        }
        if (r.length() % 2 == 1 && row != null) row.addView(new View(getContext()), new LayoutParams(0, 1, 1f));
    }

    private TextView step(String label, final int i, final int d) {
        TextView b = button(label, 15);
        b.setOnClickListener(v -> send("cnt", i, d));
        return b;
    }

    private void send(String a, int i, int d) {
        JSONObject c = DualUiClient.obj("c", "bill");
        try { c.put("a", a).put("i", i).put("d", d); } catch (JSONException ignored) {}
        client.sendCommand(c);
    }

    // ------------------------------------------------------------------ helpers

    private LayoutParams sized(int w, int left) {
        LayoutParams lp = new LayoutParams(dp(w), dp(40));
        lp.leftMargin = dp(left);
        return lp;
    }

    private LayoutParams withTop(int top) {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(top);
        return lp;
    }

    private TextView button(String label, int sp) {
        TextView b = text(label, sp, TEXT);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setBackground(rounded(BUTTON, dp(6)));
        b.setClickable(true);
        return b;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private static GradientDrawable rounded(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
