package com.rimdroid.dual;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The game's table windows (Work, Schedule, Assign, Animals) and the selected colonist's details, drawn
 * for touch on the second screen from the bridge's "panel" (stage 3). Tables: a name column, then the
 * columns scrolling sideways; cells are priorities, a day of hours to paint, choices from a list, or
 * on/off. A change is sent as {"c":"cell","p","row","col","v"} and comes back with the next state.
 */
final class DualPanelView extends FrameLayout {
    private static final int PANEL = 0xFF1F232A, BUTTON = 0xFF2C323C, ACTIVE = 0xFF3D6FB6, TEXT = 0xFFE8E8E8,
            DIM = 0xFF9AA0A8, OFF = 0xFF23272E, ON = 0xFF2E7D4F;
    private static final int[] PRIO_COLORS = { 0, 0xFF2E7D4F, 0xFF4F7D2E, 0xFF7D6A2E, 0xFF7D4A2E };

    private final DualUiClient client;
    private final LinearLayout content;
    private final LinearLayout chooser, chooserList;
    private final TextView chooserTitle;
    private String lastKey, panelId;
    private JSONObject pending;           // a state that came in while a row was being painted
    private boolean painting;
    private int brush = 1;                // schedule: the assignment painted (index into the palette)
    private String infoSection;
    private final java.util.Map<String, Boolean> folds = new java.util.HashMap<>();
    private final java.util.Set<String> expanded = new java.util.HashSet<>();

    /** Puts icon {@code id} of the game (DualUiView's icon cache) into a view. */
    interface IconBinder { void bind(android.widget.ImageView view, int id, int tint); }
    private IconBinder icons;
    void setIconBinder(IconBinder b) { icons = b; }

    DualPanelView(Context c, DualUiClient client) {
        super(c);
        this.client = client;
        setBackground(rounded(PANEL, dp(8)));
        content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(6), dp(6), dp(6), dp(6));
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // A list to choose from (an outfit, an area, a master ...), over the table.
        chooser = new LinearLayout(c);
        chooser.setOrientation(LinearLayout.VERTICAL);
        chooser.setBackground(rounded(0xF014161A, dp(8)));
        chooser.setPadding(dp(8), dp(8), dp(8), dp(8));
        chooser.setClickable(true);
        LinearLayout head = new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        chooserTitle = text("", 15, TEXT);
        chooserTitle.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(chooserTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = button("Close", 14);
        close.setPadding(dp(16), 0, dp(16), 0);
        close.setOnClickListener(v -> chooser.setVisibility(GONE));
        head.addView(close, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        chooser.addView(head);
        ScrollView sc = new ScrollView(c);
        chooserList = new LinearLayout(c);
        chooserList.setOrientation(LinearLayout.VERTICAL);
        sc.addView(chooserList);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(6);
        chooser.addView(sc, slp);
        chooser.setVisibility(GONE);
        addView(chooser, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    void render(JSONObject panel) {
        if (painting) { pending = panel; return; }
        String key = panel != null ? panel.toString() : "";
        if (key.equals(lastKey)) return;
        lastKey = key;
        String id = panel != null ? panel.optString("id") : null;
        if (id == null || !id.equals(panelId)) chooser.setVisibility(GONE);
        // Scroll positions survive the rebuild (a tap refreshes the panel), within the same window.
        java.util.List<int[]> scrolls = new java.util.ArrayList<>();
        if (id != null && id.equals(panelId)) collectScrolls(content, scrolls);
        panelId = id;
        content.removeAllViews();
        try { renderBody(panel, id); }
        finally { if (!scrolls.isEmpty()) restoreScrolls(scrolls); }
    }

    private static void collectScrolls(View v, java.util.List<int[]> out) {
        if (v instanceof ScrollView || v instanceof HorizontalScrollView) out.add(new int[] { v.getScrollX(), v.getScrollY() });
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectScrolls(g.getChildAt(i), out);
        }
    }

    /** Back to where they were, once laid out and before the first frame is drawn (no flicker). */
    private void restoreScrolls(java.util.List<int[]> saved) {
        final android.view.ViewTreeObserver vto = content.getViewTreeObserver();
        vto.addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                android.view.ViewTreeObserver o = content.getViewTreeObserver();
                if (o.isAlive()) o.removeOnPreDrawListener(this);
                java.util.List<View> now = new java.util.ArrayList<>();
                findScrolls(content, now);
                for (int i = 0; i < now.size() && i < saved.size(); i++) now.get(i).scrollTo(saved.get(i)[0], saved.get(i)[1]);
                return true;
            }
        });
    }

    private static void findScrolls(View v, java.util.List<View> out) {
        if (v instanceof ScrollView || v instanceof HorizontalScrollView) out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) findScrolls(g.getChildAt(i), out);
        }
    }

    private void renderBody(JSONObject panel, String id) {
        if (panel == null) { content.addView(status("Loading…")); return; }
        if (panel.optBoolean("error")) { content.addView(status("This window is not available on this game version.")); return; }
        if (panel.has("nodes")) renderResearch(panel);
        else if (panel.has("sections") || "Info".equals(id)) renderInfo(panel);
        else if (panel.has("groups")) renderList(panel);
        else if (panel.has("res") || panel.has("letters") || panel.has("alerts")) renderHome(panel);
        else renderTable(panel);
    }

    /** Forget what is drawn (a new connection: everything comes again). */
    void reset() { lastKey = null; }

    // ------------------------------------------------------------------ tables

    private void renderTable(JSONObject p) {
        final JSONArray cols = p.optJSONArray("cols"), rows = p.optJSONArray("rows");
        // Header: title and the window's own switches.
        LinearLayout head = new LinearLayout(getContext());
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(p.optString("title"), 16, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (p.has("prio")) {
            final boolean prio = p.optBoolean("prio");
            TextView t = button(prio ? "Manual priorities: on" : "Manual priorities: off", 13);
            t.setPadding(dp(12), 0, dp(12), 0);
            t.setBackground(rounded(prio ? ACTIVE : BUTTON, dp(6)));
            t.setOnClickListener(v -> {
                JSONObject c = DualUiClient.obj("c", "cell");
                try { c.put("p", panelId).put("col", "prioMode").put("b", !prio); } catch (JSONException ignored) {}
                client.sendCommand(c);
            });
            head.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        }
        content.addView(head);
        final JSONArray palette = p.optJSONArray("palette");
        if (palette != null) content.addView(paletteRow(palette), marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)), 6));
        if (rows == null || rows.length() == 0) { content.addView(status("Nobody here.")); return; }

        int[] widths = new int[cols != null ? cols.length() : 0];
        JSONArray firstCells = rows.optJSONObject(0) != null ? rows.optJSONObject(0).optJSONArray("cells") : null;
        for (int i = 0; i < widths.length; i++) widths[i] = dp(widthOf(firstCells != null ? firstCells.optJSONObject(i) : null));

        ScrollView vs = new ScrollView(getContext());
        LinearLayout both = new LinearLayout(getContext());
        LinearLayout names = new LinearLayout(getContext());
        names.setOrientation(LinearLayout.VERTICAL);
        HorizontalScrollView hs = new HorizontalScrollView(getContext());
        LinearLayout grid = new LinearLayout(getContext());
        grid.setOrientation(LinearLayout.VERTICAL);
        hs.addView(grid);
        both.addView(names, new LinearLayout.LayoutParams(dp(118), ViewGroup.LayoutParams.WRAP_CONTENT));
        both.addView(hs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        vs.addView(both);
        content.addView(vs, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f), 6));

        // Column headers.
        names.addView(new View(getContext()), new LinearLayout.LayoutParams(1, dp(36)));
        LinearLayout hr = new LinearLayout(getContext());
        for (int i = 0; i < widths.length; i++) {
            TextView h = text(cols.optJSONObject(i).optString("h"), 10, DIM);
            h.setGravity(Gravity.CENTER);
            h.setMaxLines(2);
            h.setEllipsize(TextUtils.TruncateAt.END);
            hr.addView(h, new LinearLayout.LayoutParams(widths[i], dp(36)));
        }
        grid.addView(hr);

        JSONObject lists = p;
        for (int r = 0; r < rows.length(); r++) {
            JSONObject row = rows.optJSONObject(r);
            if (row == null) continue;
            final String rowId = row.optString("id");
            TextView name = text(row.optString("name"), 13, TEXT);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setGravity(Gravity.CENTER_VERTICAL);
            names.addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
            LinearLayout line = new LinearLayout(getContext());
            JSONArray cells = row.optJSONArray("cells");
            for (int i = 0; i < widths.length; i++) {
                JSONObject cell = cells != null ? cells.optJSONObject(i) : null;
                String col = cols.optJSONObject(i).optString("k");
                View v = cell(cell, rowId, col, lists, palette, row.optString("name"));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(widths[i] - dp(4), dp(40));
                lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                line.addView(v, lp);
            }
            grid.addView(line);
        }
    }

    private static int widthOf(JSONObject cell) {
        String t = cell != null ? cell.optString("t") : "";
        switch (t) {
            case "prio": return 52;
            case "hours": return 24 * 22 + 4;
            case "choice": return 150;
            case "bool": return 72;
            default: return 100;
        }
    }

    private View cell(JSONObject cell, String rowId, String col, JSONObject lists, JSONArray palette, String rowName) {
        if (cell == null) return new View(getContext());
        switch (cell.optString("t")) {
            case "prio": return prioCell(cell, rowId, col);
            case "hours": return hoursCell(cell, rowId, palette);
            case "choice": return choiceCell(cell, rowId, col, lists, rowName);
            case "bool": {
                final boolean on = cell.optBoolean("v");
                final boolean disabled = cell.optBoolean("d");
                TextView b = button(on ? "✓" : disabled ? "—" : "✗", 16);
                b.setBackground(rounded(on ? ON : OFF, dp(6)));
                if (disabled) b.setAlpha(0.4f);
                b.setOnClickListener(v -> { if (disabled) toast("Not possible for this one"); else send(rowId, col, on ? 0 : 1, -1); });
                return b;
            }
            default: return text(cell.optString("v"), 12, TEXT);
        }
    }

    private View prioCell(JSONObject cell, String rowId, String col) {
        if (cell.optBoolean("d")) {
            TextView t = text("—", 14, DIM);
            t.setGravity(Gravity.CENTER);
            t.setBackground(rounded(0xFF191B20, dp(6)));
            t.setOnClickListener(v -> toast("Incapable of this work"));
            return t;
        }
        final int v = cell.optInt("v");
        boolean prio = lastKey != null && lastKey.contains("\"prio\":true");
        int skill = cell.optInt("s", -1);
        TextView t = button(v == 0 ? "" : prio ? String.valueOf(v) : "✓", 15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        // Background: how good the colonist is at it (the game's skill shading); the colour of the priority.
        int bg = v > 0 && v < PRIO_COLORS.length ? PRIO_COLORS[v] : blend(OFF, 0xFF3A4A5E, skill < 0 ? 0f : Math.min(1f, skill / 20f));
        t.setBackground(rounded(bg, dp(6)));
        t.setOnClickListener(x -> {
            int next = prio ? (v == 0 ? 1 : v >= 4 ? 0 : v + 1) : (v == 0 ? 3 : 0);
            send(rowId, col, next, -1);
        });
        t.setOnLongClickListener(x -> { send(rowId, col, 0, -1); return true; });
        if (skill < 0) return t;
        // The skill level, small in the corner, red (0) to green (20).
        android.widget.FrameLayout box = new android.widget.FrameLayout(getContext());
        box.addView(t, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView sk = new TextView(getContext());
        sk.setText(String.valueOf(skill));
        sk.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        sk.setTypeface(Typeface.DEFAULT_BOLD);
        float f = Math.max(0f, Math.min(1f, skill / 20f));
        sk.setTextColor(android.graphics.Color.HSVToColor(new float[] { 120f * f, 0.75f, 1f }));
        sk.setShadowLayer(2f, 0f, 0f, 0xFF000000);
        sk.setClickable(false);
        sk.setFocusable(false);
        android.widget.FrameLayout.LayoutParams sl = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        sl.setMargins(0, 0, dp(4), dp(1));
        box.addView(sk, sl);
        return box;
    }

    @SuppressLint("ClickableViewAccessibility")
    private View hoursCell(JSONObject cell, String rowId, JSONArray palette) {
        final JSONArray v = cell.optJSONArray("v");
        final LinearLayout row = new LinearLayout(getContext());
        final View[] hours = new View[24];
        final int[] current = new int[24];
        for (int h = 0; h < 24; h++) {
            current[h] = v != null ? v.optInt(h, -1) : -1;
            View b = new View(getContext());
            b.setBackground(rounded(colorOf(palette, current[h]), dp(3)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.MATCH_PARENT);
            lp.setMargins(dp(1), 0, dp(1), 0);
            row.addView(b, lp);
            hours[h] = b;
        }
        // Paint by tapping or dragging along the day, with the chosen assignment.
        row.setOnTouchListener((view, e) -> {
            int h = Math.max(0, Math.min(23, (int) (e.getX() / (view.getWidth() / 24f))));
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    painting = true;
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                    // fall through
                case MotionEvent.ACTION_MOVE:
                    if (current[h] != brush) {
                        current[h] = brush;
                        hours[h].setBackground(rounded(colorOf(palette, brush), dp(3)));
                        send(rowId, "hours", brush, h);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    painting = false;
                    if (pending != null) { JSONObject p = pending; pending = null; lastKey = null; post(() -> render(p)); }
                    return true;
            }
            return false;
        });
        return row;
    }

    private View paletteRow(JSONArray palette) {
        LinearLayout row = new LinearLayout(getContext());
        TextView label = text("Paint:", 13, DIM);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setPadding(0, 0, dp(8), 0);
        row.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (brush >= palette.length()) brush = 0;
        for (int i = 0; i < palette.length(); i++) {
            final int index = i;
            JSONObject e = palette.optJSONObject(i);
            TextView b = button(e != null ? e.optString("l") : "?", 13);
            b.setPadding(dp(12), 0, dp(12), 0);
            GradientDrawable d = rounded(colorOf(palette, i), dp(6));
            if (i == brush) d.setStroke(dp(3), Color.WHITE);
            b.setBackground(d);
            b.setOnClickListener(v -> { brush = index; lastKey = null; render(pendingOrLast()); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
            lp.setMargins(0, 0, dp(6), 0);
            row.addView(b, lp);
        }
        return row;
    }

    private JSONObject pendingOrLast() {
        JSONObject s = client.lastState();
        return s != null ? s.optJSONObject("panel") : null;
    }

    private static int colorOf(JSONArray palette, int i) {
        JSONObject e = palette != null && i >= 0 ? palette.optJSONObject(i) : null;
        return e != null ? (e.optInt("c") | 0xFF000000) : 0xFF3A3F47;
    }

    private View choiceCell(JSONObject cell, String rowId, String col, JSONObject lists, String rowName) {
        final JSONArray list = lists.optJSONArray(cell.optString("l"));
        final int v = cell.optInt("v", -1);
        String label = list != null && v >= 0 && v < list.length() ? list.optString(v) : "—";
        TextView b = button(label, 12);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setOnClickListener(x -> openChooser(rowName, list, v, index -> send(rowId, col, index, -1)));
        return b;
    }

    interface Picked { void pick(int index); }

    private void openChooser(String title, JSONArray list, int current, Picked picked) {
        if (list == null) return;
        chooserTitle.setText(title);
        chooserList.removeAllViews();
        for (int i = 0; i < list.length(); i++) {
            final int index = i;
            TextView b = button(list.optString(i), 15);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setPadding(dp(14), dp(8), dp(14), dp(8));
            b.setMinHeight(dp(50));
            if (i == current) b.setBackground(rounded(ACTIVE, dp(6)));
            b.setOnClickListener(x -> { chooser.setVisibility(GONE); picked.pick(index); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            chooserList.addView(b, lp);
        }
        chooser.setVisibility(VISIBLE);
        chooser.bringToFront();
    }

    private void send(String rowId, String col, int value, int hour) {
        JSONObject c = DualUiClient.obj("c", "cell");
        try {
            c.put("p", panelId).put("row", rowId).put("col", col).put("v", value);
            if (hour >= 0) c.put("h", hour);
        } catch (JSONException ignored) {}
        client.sendCommand(c);
    }

    // ------------------------------------------------------------------ research tree

    private ResearchGraphView graph;
    private String researchSel;

    private void cell(String col, String row) {
        JSONObject c = DualUiClient.obj("c", "cell");
        try { c.put("p", panelId).put("row", row).put("col", col); } catch (JSONException ignored) {}
        client.sendCommand(c);
    }

    private void renderResearch(JSONObject p) {
        LinearLayout head = new LinearLayout(getContext());
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Research", 16, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, dp(10), 0);
        head.addView(title);
        String tab = p.optString("tab", null);
        JSONArray tabs = p.optJSONArray("tabs");
        if (tabs != null && tabs.length() > 1) for (int i = 0; i < tabs.length(); i++) {
            JSONObject t = tabs.optJSONObject(i);
            if (t == null) continue;
            final String id = t.optString("id");
            TextView b = button(t.optString("l"), 13);
            b.setPadding(dp(12), 0, dp(12), 0);
            b.setBackground(rounded(id.equals(tab) ? ACTIVE : BUTTON, dp(6)));
            b.setOnClickListener(v -> { researchSel = null; cell("tab", id); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
            lp.rightMargin = dp(6);
            head.addView(b, lp);
        }
        TextView hint = text("Drag to scroll · tap a project", 12, DIM);
        hint.setGravity(Gravity.END);
        head.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(head);

        if (graph == null) {
            graph = new ResearchGraphView(getContext());
            graph.setOnNode(k -> { researchSel = k; cell("sel", k); });
        }
        if (graph.getParent() != null) ((ViewGroup) graph.getParent()).removeView(graph);
        JSONObject sel = p.optJSONObject("sel");
        graph.setData(tab, p.optJSONArray("nodes"), sel != null ? sel.optString("k") : researchSel);
        content.addView(graph, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f), 6));

        if (sel == null) return;
        LinearLayout info = new LinearLayout(getContext());
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), dp(8), dp(10), dp(8));
        info.setBackground(rounded(PANEL, dp(6)));
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text(sel.optString("l"), 15, TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String st = sel.optString("st");
        float prog = (float) sel.optDouble("p", 0);
        String stLabel = "done".equals(st) ? "Finished" : "cur".equals(st) ? "Researching · " + Math.round(prog * 100) + "%"
                : "avail".equals(st) ? (prog > 0 ? Math.round(prog * 100) + "% done" : "Available") : "Locked";
        TextView state = text(stLabel + (sel.has("cost") ? "  ·  " + sel.optInt("cost") + " pts" : ""), 13, DIM);
        state.setPadding(dp(8), 0, dp(8), 0);
        row.addView(state);
        if ("avail".equals(st)) {
            final String k = sel.optString("k");
            TextView go = button("Research", 14);
            go.setPadding(dp(16), 0, dp(16), 0);
            go.setBackground(rounded(ON, dp(6)));
            go.setOnClickListener(v -> cell("pick", k));
            row.addView(go, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        }
        info.addView(row);
        if (sel.has("why")) info.addView(text(sel.optString("why"), 12, 0xFFE0A060));
        if (sel.has("d")) {
            ScrollView ds = new ScrollView(getContext());
            TextView d = text(sel.optString("d"), 12, DIM);
            d.setPadding(0, dp(4), 0, 0);
            ds.addView(d);
            info.addView(ds, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)));
        }
        content.addView(info, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), 6));
    }

    // ------------------------------------------------------------------ lists (research, quests ...)

    private static String groupKey(String h) {
        int p = h.indexOf(" (");
        return p < 0 ? h : h.substring(0, p);
    }

    private void renderList(JSONObject p) {
        TextView title = text(p.optString("title"), 16, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(title);
        if (p.has("note")) content.addView(text(p.optString("note"), 12, DIM));
        ScrollView sc = new ScrollView(getContext());
        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(LinearLayout.VERTICAL);
        sc.addView(list);
        content.addView(sc, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f), 6));
        JSONArray groups = p.optJSONArray("groups");
        if (groups == null) return;
        for (int g = 0; g < groups.length(); g++) {
            JSONObject group = groups.optJSONObject(g);
            if (group == null) continue;
            final String key = groupKey(group.optString("h"));
            Boolean f = folds.get(key);
            final boolean folded = f != null ? f : group.optBoolean("fold");
            TextView head = text((folded ? "▸ " : "▾ ") + group.optString("h"), 14, TEXT);
            head.setTypeface(Typeface.DEFAULT_BOLD);
            head.setPadding(dp(4), dp(10), dp(4), dp(6));
            head.setOnClickListener(v -> { folds.put(key, !folded); lastKey = null; render(pendingOrLast()); });
            list.addView(head);
            if (folded) continue;
            JSONArray items = group.optJSONArray("items");
            if (items != null) for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it != null) list.addView(listItem(it), marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), 4));
            }
        }
    }

    private View listItem(JSONObject it) {
        final String k = it.optString("k"), desc = it.optString("desc", "");
        final boolean act = it.optBoolean("act"), clip = it.optBoolean("clip"), go = it.optBoolean("go");
        String st = it.optString("st", "");
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable bg = rounded(act ? BUTTON : 0xFF262A31, dp(6));
        if ("cur".equals(st)) bg.setStroke(dp(2), ACTIVE);
        if ("bad".equals(st)) bg.setStroke(dp(2), 0xFFB04A3A);
        row.setBackground(bg);
        if ("done".equals(st)) row.setAlpha(0.6f);
        LinearLayout top = new LinearLayout(getContext());
        top.setGravity(Gravity.CENTER_VERTICAL);
        if (it.has("ic") && icons != null) {
            android.widget.ImageView iv = new android.widget.ImageView(getContext());
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(dp(30), dp(30));
            il.rightMargin = dp(8);
            top.addView(iv, il);
            icons.bind(iv, it.optInt("ic"), 0);
        }
        TextView label = text(it.optString("l"), 14, TEXT);
        if (clip && !expanded.contains(k)) {
            label.setMaxLines(2);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        top.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (it.has("sub")) {
            TextView sub = text(it.optString("sub"), 12, DIM);
            sub.setGravity(Gravity.END);
            top.addView(sub, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        row.addView(top);
        if (it.has("bar")) row.addView(bar((float) it.optDouble("bar")), marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)), 4));
        if (expanded.contains(k) && !desc.isEmpty()) {
            TextView d = text(desc, 12, DIM);
            d.setPadding(0, dp(6), 0, 0);
            row.addView(d);
        }
        if (expanded.contains(k) && go) {
            TextView b = text("Show on map", 13, TEXT);
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(12), dp(8), dp(12), dp(8));
            b.setBackground(rounded(ACTIVE, dp(6)));
            b.setOnClickListener(v -> {
                JSONObject c = DualUiClient.obj("c", "cell");
                try { c.put("p", panelId).put("row", k).put("col", "go"); } catch (JSONException ignored) {}
                client.sendCommand(c);
            });
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bl.topMargin = dp(8);
            row.addView(b, bl);
        }
        final boolean opens = !desc.isEmpty() || clip || go;
        row.setOnClickListener(v -> {
            if (act) {
                JSONObject c = DualUiClient.obj("c", "cell");
                try { c.put("p", panelId).put("row", k).put("col", "pick"); } catch (JSONException ignored) {}
                client.sendCommand(c);
            } else if (opens) {
                if (!expanded.remove(k)) expanded.add(k);
                lastKey = null;
                render(pendingOrLast());
            }
        });
        row.setOnLongClickListener(v -> {
            if (opens) { if (!expanded.remove(k)) expanded.add(k); lastKey = null; render(pendingOrLast()); }
            return true;
        });
        return row;
    }

    private View bar(float f) {
        LinearLayout bar = new LinearLayout(getContext());
        bar.setBackground(rounded(0xFF15171B, dp(3)));
        View fill = new View(getContext());
        fill.setBackground(rounded(f < 0.25f ? 0xFFB04A3A : f < 0.5f ? 0xFFB0903A : 0xFF3A9A5A, dp(3)));
        bar.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.001f, f)));
        bar.addView(new View(getContext()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.001f, 1f - f)));
        return bar;
    }

    // ------------------------------------------------------------------ home: readouts, letters, alerts, resources

    private void renderHome(JSONObject h) {
        StringBuilder line = new StringBuilder();
        for (String k : new String[] { "date", "season", "weather", "temp" }) {
            String v = h.optString(k, "");
            if (v.isEmpty()) continue;
            if (line.length() > 0) line.append("  ·  ");
            line.append(v);
        }
        TextView readout = text(line.toString(), 14, TEXT);
        readout.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(readout);

        LinearLayout cols = new LinearLayout(getContext());
        content.addView(cols, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f), 6));
        ScrollView leftScroll = new ScrollView(getContext());
        LinearLayout left = new LinearLayout(getContext());
        left.setOrientation(LinearLayout.VERTICAL);
        leftScroll.addView(left);
        cols.addView(leftScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f));
        ScrollView rightScroll = new ScrollView(getContext());
        LinearLayout right = new LinearLayout(getContext());
        right.setOrientation(LinearLayout.VERTICAL);
        rightScroll.addView(right);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rlp.leftMargin = dp(8);
        cols.addView(rightScroll, rlp);

        JSONArray msgs = h.optJSONArray("msgs");
        if (msgs != null && msgs.length() > 0) {
            left.addView(heading("Messages"));
            for (int i = 0; i < msgs.length(); i++) {
                JSONObject m = msgs.optJSONObject(i);
                if (m == null) continue;
                final int index = m.optInt("i");
                TextView t = text(m.optString("l"), 13, TEXT);
                t.setPadding(dp(10), dp(6), dp(8), dp(6));
                t.setBackground(rounded(0xFF262A31, dp(6)));
                if (m.optBoolean("go")) t.setOnClickListener(v -> home("msg", index));
                left.addView(t, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), 4));
            }
        }
        JSONArray letters = h.optJSONArray("letters");
        left.addView(heading("Letters" + (letters != null && letters.length() > 0 ? " (" + letters.length() + ")" : "")));
        if (letters == null || letters.length() == 0) left.addView(text("No letters.", 12, DIM));
        else for (int i = 0; i < letters.length(); i++) {
            JSONObject l = letters.optJSONObject(i);
            if (l == null) continue;
            final int index = l.optInt("i");
            TextView b = button(l.optString("l"), 13);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setPadding(dp(10), dp(8), dp(8), dp(8));
            GradientDrawable d = rounded(BUTTON, dp(6));
            if (l.has("c")) d.setStroke(dp(3), l.optInt("c") | 0xFF000000);
            b.setBackground(d);
            b.setOnClickListener(v -> home("letter", index));
            b.setOnLongClickListener(v -> { home("letterDismiss", index); toast("Letter dismissed"); return true; });
            left.addView(b, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), 4));
        }

        JSONArray alerts = h.optJSONArray("alerts");
        left.addView(heading("Alerts" + (alerts != null && alerts.length() > 0 ? " (" + alerts.length() + ")" : "")));
        if (alerts == null || alerts.length() == 0) left.addView(text("All quiet.", 12, DIM));
        else for (int i = 0; i < alerts.length(); i++) {
            JSONObject a = alerts.optJSONObject(i);
            if (a == null) continue;
            final int index = a.optInt("i");
            final String x = a.optString("x", "");
            String p = a.optString("p", "");
            int color = "Critical".equals(p) ? 0xFFB04A3A : "High".equals(p) ? 0xFFB0903A : BUTTON;
            TextView b = button(a.optString("l"), 13);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setPadding(dp(10), dp(8), dp(8), dp(8));
            b.setBackground(rounded(color == BUTTON ? BUTTON : blend(BUTTON, color, 0.6f), dp(6)));
            b.setOnClickListener(v -> home("alert", index));
            b.setOnLongClickListener(v -> { if (!x.isEmpty()) toast(x); return true; });
            left.addView(b, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), 4));
        }

        JSONArray res = h.optJSONArray("res");
        right.addView(heading("Resources"));
        if (res == null || res.length() == 0) right.addView(text("Nothing stored yet.", 12, DIM));
        else for (int i = 0; i < res.length(); i++) {
            JSONObject r = res.optJSONObject(i);
            if (r == null) continue;
            LinearLayout row = new LinearLayout(getContext());
            row.setGravity(Gravity.CENTER_VERTICAL);
            android.widget.ImageView iv = new android.widget.ImageView(getContext());
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            row.addView(iv, new LinearLayout.LayoutParams(dp(26), dp(26)));
            int ic = r.optInt("ic", -1);
            if (ic >= 0 && icons != null) icons.bind(iv, ic, 0); else iv.setVisibility(INVISIBLE);
            TextView n = text(String.valueOf(r.optInt("n")), 13, TEXT);
            n.setTypeface(Typeface.DEFAULT_BOLD);
            n.setPadding(dp(6), 0, dp(6), 0);
            row.addView(n, new LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView l = text(r.optString("l"), 13, DIM);
            l.setSingleLine(true);
            l.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            right.addView(row, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30)), 2));
        }
    }

    private TextView heading(String s) {
        TextView t = text(s, 14, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(2), dp(8), 0, dp(2));
        return t;
    }

    private void home(String cmd, int index) {
        JSONObject c = DualUiClient.obj("c", cmd);
        try { c.put("i", index); } catch (JSONException ignored) {}
        client.sendCommand(c);
    }

    // ------------------------------------------------------------------ colonist info

    private void renderInfo(JSONObject p) {
        // No title: the name stands right above (the selection's row).
        JSONArray sections = p.optJSONArray("sections");
        if (sections == null || sections.length() == 0) return;
        JSONObject shown = null;
        HorizontalScrollView hs = new HorizontalScrollView(getContext());
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = new LinearLayout(getContext());
        hs.addView(tabs);
        for (int i = 0; i < sections.length(); i++) {
            JSONObject s = sections.optJSONObject(i);
            if (s == null) continue;
            final String h = s.optString("h");
            if (infoSection == null) infoSection = h;
            if (h.equals(infoSection)) shown = s;
        }
        if (shown == null) { shown = sections.optJSONObject(0); infoSection = shown != null ? shown.optString("h") : null; }
        for (int i = 0; i < sections.length(); i++) {
            JSONObject s = sections.optJSONObject(i);
            if (s == null) continue;
            final String h = s.optString("h");
            TextView b = button(h, 13);
            b.setPadding(dp(14), 0, dp(14), 0);
            b.setBackground(rounded(h.equals(infoSection) ? ACTIVE : BUTTON, dp(6)));
            b.setOnClickListener(v -> { infoSection = h; lastKey = null; render(pendingOrLast()); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            lp.rightMargin = dp(6);
            tabs.addView(b, lp);
        }
        content.addView(hs, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), 6));

        ScrollView sc = new ScrollView(getContext());
        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(LinearLayout.VERTICAL);
        sc.addView(list);
        content.addView(sc, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f), 6));
        JSONArray lines = shown != null ? shown.optJSONArray("lines") : null;
        if (lines == null || lines.length() == 0) { list.addView(status("Nothing to show.")); return; }
        for (int i = 0; i < lines.length(); i++) {
            JSONObject l = lines.optJSONObject(i);
            if (l == null) continue;
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(8), dp(6), dp(8), dp(6));
            row.setBackground(rounded(i % 2 == 0 ? 0xFF262A31 : PANEL, dp(4)));
            LinearLayout top = new LinearLayout(getContext());
            TextView label = text(l.optString("l"), 14, TEXT);
            top.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (l.has("v")) {
                TextView value = text(l.optString("v"), 13, DIM);
                value.setGravity(Gravity.END);
                value.setMaxLines(2);
                top.addView(value, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            row.addView(top);
            if (l.has("bar")) {
                float f = (float) l.optDouble("bar");
                LinearLayout bar = new LinearLayout(getContext());
                bar.setBackground(rounded(0xFF15171B, dp(3)));
                View fill = new View(getContext());
                fill.setBackground(rounded(f < 0.25f ? 0xFFB04A3A : f < 0.5f ? 0xFFB0903A : 0xFF3A9A5A, dp(3)));
                bar.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.001f, f)));
                bar.addView(new View(getContext()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.001f, 1f - f)));
                row.addView(bar, marginTop(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)), 4));
            }
            list.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    // ------------------------------------------------------------------ helpers

    private TextView status(String s) {
        TextView t = text(s, 14, DIM);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(24), 0, dp(24));
        return t;
    }

    private void toast(String s) { Toast.makeText(getContext(), s, Toast.LENGTH_SHORT).show(); }

    private TextView button(String label, int sp) {
        TextView b = text(label, sp, TEXT);
        b.setGravity(Gravity.CENTER);
        b.setBackground(rounded(BUTTON, dp(6)));
        b.setPadding(dp(4), dp(2), dp(4), dp(2));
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

    private LinearLayout.LayoutParams marginTop(LinearLayout.LayoutParams lp, int dpTop) {
        lp.topMargin = dp(dpTop);
        return lp;
    }

    private static GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000 | (Math.round(ar + (br - ar) * t) << 16) | (Math.round(ag + (bg - ag) * t) << 8) | Math.round(ab + (bb - ab) * t);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
