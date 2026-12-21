package com.rimdroid.dual;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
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
 * The game's UI rebuilt for the second screen (stage 1): game speed, the selection with its info and
 * its commands (gizmos), and the main tabs. Everything comes from DualUiClient's state; a tap sends
 * the matching command. Built for touch: big targets, scrolls where it does not fit.
 */
public final class DualUiView extends LinearLayout implements DualUiClient.Listener {
    private static final int BG = 0xFF14161A, PANEL = 0xFF1F232A, BUTTON = 0xFF2C323C, ACTIVE = 0xFF3D6FB6,
            TOGGLE_ON = 0xFF2E7D4F, TOGGLE_OFF = 0xFF7D2E2E, TEXT = 0xFFE8E8E8, DIM = 0xFF9AA0A8;

    private final DualUiClient client;
    private final Runnable onTouchpad, onEscape;
    private final LinearLayout speedRow;
    private final TextView selLabel, selInfo, status;
    private final View deselect;
    private final FlowLayout gizmos;
    private final LinearLayout tabs;
    private final LinearLayout menuPanel, menuList;
    private final TextView menuTitle;
    private int version, menuId;
    private String lastTabsKey, lastGizmosKey, lastMenuKey, lastArchKey, lastCatsKey;
    // Architect (stage 3): the build menu on this screen instead of the game's tab window.
    private static final String ARCHITECT = "Architect";
    private boolean archMode;
    // The game's table windows and the colonist's details (stage 3): a tab's defName or "Info"; null: none.
    private static final String INFO = "Info";
    private String panelMode;
    private final java.util.Set<String> panelTabs = new java.util.HashSet<>();
    private final DualPanelView panelView;
    private final TextView infoButton;
    private LinearLayout settingsPanel;

    /** What the top screen leaves out while this screen shows it (kept for every game). */
    private static final String MSGS = "DualMessages", WEATHER = "DualWeather", OVERLAYS = "DualOverlays";
    private static final int UNREAD = 0xFFC9782A;
    private TextView[] viewButtons;
    private int seenMsgN = -1, msgN;

    private static final String[][] HIDE_OPTIONS = {
            { "bar", "Menu bar and selection pane", "The tabs and commands are down here." },
            { "letters", "Letters", "Shown down here when no tab is open." },
            { "alerts", "Alerts", "Shown down here when no tab is open." },
            { "res", "Resources", "Shown down here when no tab is open. The top uses the grouped list while hidden." },
            { "learn", "Learning helper", "The game's tips in the top right corner." },
            { "msgs", "Messages", "The lines top left. Down here: ✉ (orange while unread)." },
            { "hud", "Time, weather and overlay buttons", "The game draws date, time controls, weather, temperature and the overlay buttons as one block, so they hide together, with the cursor info, tooltips, messages and the colonist bar. Down here: ☀ and ▦." },
    };

    private android.content.SharedPreferences prefs() {
        return getContext().getSharedPreferences("dual_ui", Context.MODE_PRIVATE);
    }

    private JSONObject hideConfig() {
        JSONObject o = new JSONObject();
        android.content.SharedPreferences p = prefs();
        try {
            for (String[] opt : HIDE_OPTIONS) o.put(opt[0], p.getBoolean("hide_" + opt[0], true));
            o.put("zoomMin", p.getInt("zoom_min", 6));
        } catch (JSONException ignored) {}
        return o;
    }

    private LinearLayout gameMenu;
    private boolean canSave = true, quitArmed;

    /** Esc: closes what is open down here; with nothing open, the game menu. */
    private void escape() {
        if (settingsPanel.getVisibility() == VISIBLE) { settingsPanel.setVisibility(GONE); return; }
        if (gameMenu.getVisibility() == VISIBLE) { gameMenu.setVisibility(GONE); return; }
        if (menuPanel.getVisibility() == VISIBLE && !menuIsDialog) { command("menuClose", "id", menuId); return; }
        if (archMode) { setArchMode(false); return; }
        if (panelMode != null) { setPanelMode(null); return; }
        showGameMenu();
    }

    private void showGameMenu() {
        quitArmed = false;
        gameMenu.removeAllViews();
        fillGameMenu(gameMenu);
        gameMenu.setVisibility(VISIBLE);
    }

    private LinearLayout buildGameMenu(Context context) {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(VERTICAL);
        panel.setPadding(dp(14), dp(10), dp(14), dp(10));
        panel.setBackground(rounded(0xF01F232A, dp(8)));
        panel.setClickable(true);
        panel.setVisibility(GONE);
        return panel;
    }

    private void fillGameMenu(LinearLayout panel) {
        Context context = getContext();
        TextView title = text("Menu", 16, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, dp(8));
        panel.addView(title);
        LinearLayout cols = new LinearLayout(context);
        panel.addView(cols, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout left = new LinearLayout(context), right = new LinearLayout(context);
        left.setOrientation(VERTICAL);
        right.setOrientation(VERTICAL);
        cols.addView(left, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LayoutParams rlp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = dp(10);
        cols.addView(right, rlp);
        menuButton(left, "Resume", BUTTON, () -> gameMenu.setVisibility(GONE));
        if (canSave) menuButton(left, "Save", BUTTON, () -> gameAction("save"));
        if (canSave) menuButton(left, "Load", BUTTON, () -> gameAction("load"));
        menuButton(left, "Options", BUTTON, () -> gameAction("options"));
        menuButton(right, "Settings for this screen", BUTTON, () -> { gameMenu.setVisibility(GONE); settingsPanel.setVisibility(VISIBLE); });
        menuButton(right, "Esc on the top screen", BUTTON, () -> { gameMenu.setVisibility(GONE); if (onEscape != null) onEscape.run(); });
        if (canSave) {
            final TextView[] quit = new TextView[1];
            quit[0] = menuButton(right, "Quit to main menu", 0xFF5A2E2E, () -> {
                if (!quitArmed) { quitArmed = true; quit[0].setText("Unsaved progress is lost. Tap again to quit."); return; }
                gameAction("mainMenu");
            });
        }
        TextView note = text("Save, Load and Options open on the top screen.", 12, DIM);
        note.setPadding(0, dp(8), 0, 0);
        panel.addView(note);
    }

    private TextView menuButton(LinearLayout parent, String label, int color, Runnable r) {
        TextView b = button(label, 15);
        b.setBackground(rounded(color, dp(6)));
        b.setMinHeight(dp(52));
        b.setOnClickListener(v -> r.run());
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        parent.addView(b, lp);
        return b;
    }

    private void gameAction(String a) {
        gameMenu.setVisibility(GONE);
        JSONObject c = DualUiClient.obj("c", "gameMenu");
        try { c.put("a", a); } catch (JSONException ignored) {}
        client.sendCommand(c);
    }

    private LinearLayout buildSettings(Context context) {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(VERTICAL);
        panel.setPadding(dp(14), dp(10), dp(14), dp(10));
        panel.setBackground(rounded(0xF01F232A, dp(8)));
        panel.setClickable(true);
        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Settings", 16, TEXT);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        head.addView(title, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = button("Close", 14);
        close.setPadding(dp(16), 0, dp(16), 0);
        close.setOnClickListener(v -> panel.setVisibility(GONE));
        head.addView(close, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        panel.addView(head);

        ScrollView scroll = new ScrollView(context);
        LinearLayout cols = new LinearLayout(context);
        scroll.addView(cols);
        panel.addView(scroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout left = new LinearLayout(context), right = new LinearLayout(context);
        left.setOrientation(VERTICAL);
        right.setOrientation(VERTICAL);
        cols.addView(left, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LayoutParams rlp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = dp(18);
        cols.addView(right, rlp);

        left.addView(section("Top screen: hide"));
        TextView note = text("Applies at once.", 12, DIM);
        note.setPadding(0, 0, 0, dp(6));
        left.addView(note);
        java.util.List<android.widget.Switch> covered = new java.util.ArrayList<>();
        TextView coveredNote = text("Hidden anyway while \"Time, weather and map info\" is on: the game hides them all together then.", 12, 0xFFE0A060);
        coveredNote.setPadding(0, 0, 0, dp(6));
        Runnable showCovered = () -> {
            boolean hud = prefs().getBoolean("hide_hud", true);
            for (android.widget.Switch c : covered) { c.setEnabled(!hud); c.setAlpha(hud ? 0.45f : 1f); }
            coveredNote.setVisibility(hud ? VISIBLE : GONE);
        };
        left.addView(coveredNote);
        for (String[] opt : HIDE_OPTIONS) {
            final String key = "hide_" + opt[0];
            android.widget.Switch sw = new android.widget.Switch(context);
            if (!"hud".equals(opt[0])) covered.add(sw);
            sw.setText(opt[1]);
            sw.setTextColor(TEXT);
            sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            sw.setChecked(prefs().getBoolean(key, true));
            sw.setMinHeight(dp(48));
            sw.setOnCheckedChangeListener((b, on) -> {
                prefs().edit().putBoolean(key, on).apply();
                client.setHideConfig(hideConfig());
                showCovered.run();
            });
            left.addView(sw, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView d = text(opt[2], 12, DIM);
            d.setPadding(0, 0, 0, dp(6));
            left.addView(d);
        }

        showCovered.run();

        // Controller: layout and the cursor stick (kept for every game).
        android.content.SharedPreferences pad = com.rimdroid.input.GamepadTuning.prefs(context);
        right.addView(section("Controller"));
        LinearLayout layouts = new LinearLayout(context);
        TextView[] lb = new TextView[2];
        String[][] names = { { com.rimdroid.input.GamepadTuning.CLASSIC, "Classic" }, { com.rimdroid.input.GamepadTuning.TRIGGERS, "Triggers click" } };
        TextView layoutHelp = text("", 12, DIM);
        Runnable showLayout = () -> {
            boolean classic = !com.rimdroid.input.GamepadTuning.TRIGGERS.equals(pad.getString(com.rimdroid.input.GamepadTuning.LAYOUT, com.rimdroid.input.GamepadTuning.CLASSIC));
            lb[0].setBackground(rounded(classic ? ACTIVE : BUTTON, dp(6)));
            lb[1].setBackground(rounded(classic ? BUTTON : ACTIVE, dp(6)));
            layoutHelp.setText(classic
                    ? "A select (walls, floors, zones: press to start, press again to place) · B back · X next colonist · Y next tab · Option (Select) pause · R3 orders (right click) · LT/RT speed (rotate while placing) · L3 Shift · Start menu · LB/RB zoom"
                    : "RT left click · LT right click · A Enter · B Esc · X Architect · Y pause · LB/RB zoom");
        };
        for (int i = 0; i < 2; i++) {
            final String id = names[i][0];
            lb[i] = button(names[i][1], 14);
            lb[i].setOnClickListener(v -> { pad.edit().putString(com.rimdroid.input.GamepadTuning.LAYOUT, id).apply(); showLayout.run(); });
            LayoutParams lp = new LayoutParams(0, dp(44), 1f);
            if (i == 0) lp.rightMargin = dp(6);
            layouts.addView(lb[i], lp);
        }
        right.addView(layouts);
        layoutHelp.setPadding(0, dp(4), 0, dp(6));
        right.addView(layoutHelp);
        showLayout.run();
        right.addView(slider(pad, com.rimdroid.input.GamepadTuning.SENSITIVITY, "Cursor speed", 100, 30, 300, "%"));
        right.addView(slider(pad, com.rimdroid.input.GamepadTuning.ACCEL, "Acceleration (held stick)", 30, 0, 100, "%"));
        right.addView(slider(pad, com.rimdroid.input.GamepadTuning.DEADZONE, "Deadzone", 15, 3, 40, "%"));

        right.addView(section("Camera"));
        android.view.View zoom = slider(prefs(), "zoom_min", "Closest zoom (game: 11, lower = closer)", 6, 2, 11, "");
        right.addView(zoom);

        panel.setVisibility(GONE);
        client.setHideConfig(hideConfig());
        return panel;
    }

    private TextView section(String s) {
        TextView t = text(s, 15, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(8), 0, dp(4));
        return t;
    }

    /** A labelled slider stored as an int in {@code p}; the zoom one also goes to the game. */
    private View slider(android.content.SharedPreferences p, String key, String label, int def, int min, int max, String unit) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(VERTICAL);
        TextView t = text("", 13, TEXT);
        box.addView(t);
        android.widget.SeekBar bar = new android.widget.SeekBar(getContext());
        bar.setMax(max - min);
        int v = Math.max(min, Math.min(max, p.getInt(key, def)));
        bar.setProgress(v - min);
        t.setText(label + ": " + v + unit);
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int progress, boolean user) {
                int value = progress + min;
                t.setText(label + ": " + value + unit);
                if (!user) return;
                p.edit().putInt(key, value).apply();
                if (p == prefs()) client.setHideConfig(hideConfig());
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) {}
        });
        box.addView(bar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        box.setPadding(0, 0, 0, dp(4));
        return box;
    }

    // ---- the controller's B and Start (GamepadHandler.Actions) ----------------------------------------

    private static DualUiView current;

    /** B: closes what is open down here; else (nothing to cancel in the game either) nothing. */
    public static boolean controllerBack() {
        DualUiView v = current;
        if (v == null || !v.isShown()) return false;
        if (v.settingsPanel.getVisibility() == VISIBLE || v.gameMenu.getVisibility() == VISIBLE
                || (v.menuPanel.getVisibility() == VISIBLE && !v.menuIsDialog) || v.archMode || v.panelMode != null) {
            v.escape();
            return true;
        }
        JSONObject s = v.client.lastState();
        JSONObject sel = s != null ? s.optJSONObject("sel") : null;
        boolean somethingToCancel = (s != null && s.optJSONObject("placing") != null) || (sel != null && sel.optInt("count") > 0);
        return !somethingToCancel;   // the game's Escape cancels a placement or clears the selection
    }

    private static JSONObject currentState() {
        DualUiView v = current;
        return v != null && v.isShown() ? v.client.lastState() : null;
    }

    public static boolean controllerPlacing() {
        JSONObject s = currentState();
        return s != null && s.optJSONObject("placing") != null;
    }

    public static boolean controllerDragPlacing() {
        JSONObject s = currentState();
        JSONObject p = s != null ? s.optJSONObject("placing") : null;
        return p != null && p.optInt("drag") > 0;
    }

    /** A colonist (or several selected things, a drafted group) can take orders. */
    public static boolean controllerOrdersTarget() {
        JSONObject s = currentState();
        if (s == null) return true;
        JSONObject sel = s.optJSONObject("sel");
        return sel != null && (sel.optBoolean("pawn") || sel.optInt("count") > 1);
    }

    public static boolean controllerSpeed(int d) {
        DualUiView v = current;
        if (v == null || !v.isShown()) return false;
        v.command("speedStep", "d", d);
        return true;
    }

    /** Y: the next tab shown on this screen (Architect, Work, ...); after the last, none (home). */
    public static boolean controllerNextTab() {
        DualUiView v = current;
        if (v == null || !v.isShown()) return false;
        JSONObject s = v.client.lastState();
        JSONArray list = s != null ? s.optJSONArray("tabs") : null;
        if (list == null) return false;
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject t = list.optJSONObject(i);
            if (t == null || t.optBoolean("disabled")) continue;
            String id = t.optString("id");
            if (ARCHITECT.equals(id) || v.panelTabs.contains(id)) ids.add(id);
        }
        if (ids.isEmpty()) return false;
        v.settingsPanel.setVisibility(GONE);
        v.gameMenu.setVisibility(GONE);
        String cur = v.archMode ? ARCHITECT : v.panelMode;
        int at = cur != null ? ids.indexOf(cur) : -1;
        String next = at + 1 < ids.size() ? ids.get(at + 1) : null;
        if (ARCHITECT.equals(next)) v.setArchMode(true);
        else if (next != null) v.setPanelMode(next);
        else { if (v.archMode) v.setArchMode(false); if (v.panelMode != null) v.setPanelMode(null); }
        return true;
    }

    /** B during a drag: the game drops the designator (nothing is placed). */
    public static boolean controllerCancelPlacing() {
        DualUiView v = current;
        if (v == null || !v.isShown() || v.client.lastState() == null) return false;
        v.command("archCancel", null, 0);
        return true;
    }

    /** Pause / resume, from the controller. */
    public static boolean controllerPause() {
        DualUiView v = current;
        if (v == null || !v.isShown()) return false;
        v.client.sendCommand(DualUiClient.obj("c", "pause"));
        return true;
    }

    /** X: the next colonist, with whatever is open down here closed, so their view shows. */
    public static boolean controllerNextColonist() {
        DualUiView v = current;
        if (v == null || !v.isShown()) return false;
        v.settingsPanel.setVisibility(GONE);
        v.gameMenu.setVisibility(GONE);
        if (v.menuPanel.getVisibility() == VISIBLE && !v.menuIsDialog) v.command("menuClose", "id", v.menuId);
        if (v.archMode) v.setArchMode(false);
        if (v.panelMode != null) v.setPanelMode(null);
        v.command("nextColonist", "d", 1);
        return true;
    }

    /** Start: the game menu down here. */
    public static boolean controllerMenu() {
        DualUiView v = current;
        if (v == null || !v.isShown()) return false;
        if (v.gameMenu.getVisibility() == VISIBLE) v.gameMenu.setVisibility(GONE);
        else { v.settingsPanel.setVisibility(GONE); v.showGameMenu(); }
        return true;
    }

    private final DualPanelView homeView;     // letters, alerts, resources: while nothing else is shown
    private boolean menuIsDialog;
    private TextView menuCloseButton;
    private String archCat;
    private final View gizmoScroll;
    private LinearLayout pawnBox, gizmoRow;
    private FrameLayout infoHost, middle;
    private boolean pawnMode, storeMode, billsMode, rowMode;
    private DualBillsView billsView;
    private String lastBillsKey;
    private String lastSelKey;
    private DualStorageView storeView;
    private String requestedPanel;
    private final LinearLayout archPanel, archCats, placingBar;
    private LinearLayout styleBox;
    private android.widget.ImageView styleIcon;
    private TextView styleLabel;
    private int lastStyleIc = -1;
    private HorizontalScrollView matsScroll;
    private LinearLayout matsRow;
    private String lastMatsKey;
    private final FlowLayout archItems;
    private final TextView placingLabel;
    private final android.widget.ImageView placingIcon;
    private final View rotLeft, rotRight;

    public DualUiView(Context context, DualUiClient client, Runnable onTouchpad, Runnable onEscape) {
        super(context);
        this.client = client;
        current = this;
        this.onTouchpad = onTouchpad;
        this.onEscape = onEscape;
        setOrientation(VERTICAL);
        setBackgroundColor(BG);
        int pad = dp(6);
        setPadding(pad, pad, pad, pad);

        // Top row: speed, selection name, deselect, touchpad, escape.
        LinearLayout top = new LinearLayout(context);
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        speedRow = new LinearLayout(context);
        speedRow.setOrientation(HORIZONTAL);
        String[] speedLabels = { "❚❚", "▶", "▶▶", "▶▶▶" };
        for (int i = 0; i < speedLabels.length; i++) {
            final int speed = i;
            TextView b = button(speedLabels[i], 13);
            b.setSingleLine(true);
            b.setPadding(0, 0, 0, 0);
            b.setOnClickListener(v -> {
                if (speed == 0) command("pause", null, 0);
                else command("speed", "v", speed);
            });
            speedRow.addView(b, new LayoutParams(0, dp(44), 1f));
            margin(b, 0, 0, dp(4), 0);
        }
        // The speed and view buttons share what the row leaves free (less while Info and ✕ show).
        top.addView(speedRow, new LayoutParams(0, dp(44), 4f));
        // Messages (orange while some are unread), weather & date, the map overlays: views of what
        // the top screen hides.
        String[][] views = { { MSGS, "✉" }, { WEATHER, "☀" }, { OVERLAYS, "▦" } };
        viewButtons = new TextView[views.length];
        for (int i = 0; i < views.length; i++) {
            final String id = views[i][0];
            TextView b = button("", 18);
            b.setForeground(new Glyph(i, dp(1)));
            b.setOnClickListener(v -> setPanelMode(id.equals(panelMode) ? null : id));
            top.addView(b, new LayoutParams(0, dp(44), 1f));
            margin(b, i == 0 ? 0 : dp(4), 0, 0, 0);   // the last speed button's own margin makes the first gap
            viewButtons[i] = b;
        }
        selLabel = text("", 16, TEXT);
        selLabel.setTypeface(Typeface.DEFAULT_BOLD);
        selLabel.setMaxLines(2);
        selLabel.setEllipsize(TextUtils.TruncateAt.END);
        selLabel.setPadding(dp(4), dp(6), dp(4), 0);
        // (the name has its own row below)
        infoButton = button("Info", 13);
        infoButton.setOnClickListener(v -> setPanelMode(INFO.equals(panelMode) ? null : INFO));
        top.addView(infoButton, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        infoButton.setPadding(dp(12), 0, dp(12), 0);
        deselect = button("✕", 16);
        deselect.setOnClickListener(v -> command("deselect", null, 0));
        top.addView(deselect, new LayoutParams(dp(44), dp(44)));
        margin(deselect, dp(4), 0, 0, 0);
        TextView gear = button("Options", 13);
        gear.setPadding(dp(12), 0, dp(12), 0);
        gear.setOnClickListener(v -> settingsPanel.setVisibility(settingsPanel.getVisibility() == VISIBLE ? GONE : VISIBLE));
        top.addView(gear, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        margin(gear, dp(4), 0, 0, 0);
        TextView pad2 = button("Touchpad", 13);
        pad2.setOnClickListener(v -> { if (onTouchpad != null) onTouchpad.run(); });
        top.addView(pad2, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        margin(pad2, dp(4), 0, 0, 0);
        pad2.setVisibility(GONE);   // not needed for now; the switch to the touch controls stays in code
        TextView esc = button("Esc", 14);
        esc.setOnClickListener(v -> escape());
        top.addView(esc, new LayoutParams(dp(56), dp(44)));
        margin(esc, dp(4), 0, 0, 0);
        addView(top);

        // Selection info.
        addView(selLabel, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        selInfo = text("", 12, DIM);
        selInfo.setMaxLines(4);
        selInfo.setEllipsize(TextUtils.TruncateAt.END);
        selInfo.setPadding(dp(4), dp(4), dp(4), dp(4));
        addView(selInfo, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // What is being placed (a building, a zone, an order), with rotation and cancel.
        placingBar = new LinearLayout(context);
        placingBar.setOrientation(HORIZONTAL);
        placingBar.setGravity(Gravity.CENTER_VERTICAL);
        placingBar.setBackground(rounded(0xFF26344A, dp(8)));
        placingBar.setPadding(dp(8), dp(4), dp(4), dp(4));
        placingLabel = text("", 14, TEXT);
        placingLabel.setSingleLine(true);
        placingLabel.setEllipsize(TextUtils.TruncateAt.END);
        placingIcon = new android.widget.ImageView(context);
        placingIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        placingBar.addView(placingIcon, new LayoutParams(dp(40), dp(40)));
        margin(placingIcon, 0, 0, dp(8), 0);
        placingBar.addView(placingLabel, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView rl = button("⟲", 18);
        rl.setOnClickListener(v -> command("archRotate", "d", -1));
        placingBar.addView(rl, new LayoutParams(dp(52), dp(44)));
        margin(rl, dp(4), 0, 0, 0);
        TextView rr = button("⟳", 18);
        rr.setOnClickListener(v -> command("archRotate", "d", 1));
        placingBar.addView(rr, new LayoutParams(dp(52), dp(44)));
        margin(rr, dp(4), 0, 0, 0);
        rotLeft = rl;
        rotRight = rr;
        // A dragged designator's draw style (rectangle, line ...): LT / RT on the controller.
        styleBox = new LinearLayout(context);
        styleBox.setGravity(Gravity.CENTER_VERTICAL);
        TextView sl = button("LT ◀", 13);
        sl.setOnClickListener(v -> command("drawStyle", "d", -1));
        styleBox.addView(sl, new LayoutParams(dp(56), dp(44)));
        styleIcon = new android.widget.ImageView(context);
        styleIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        styleBox.addView(styleIcon, new LayoutParams(dp(36), dp(36)));
        margin(styleIcon, dp(6), 0, dp(2), 0);
        styleLabel = text("", 13, TEXT);
        styleLabel.setSingleLine(true);
        styleLabel.setEllipsize(TextUtils.TruncateAt.END);
        styleBox.addView(styleLabel, new LayoutParams(dp(110), ViewGroup.LayoutParams.WRAP_CONTENT));
        margin(styleLabel, dp(4), 0, dp(4), 0);
        TextView sr = button("▶ RT", 13);
        sr.setOnClickListener(v -> command("drawStyle", "d", 1));
        styleBox.addView(sr, new LayoutParams(dp(56), dp(44)));
        styleBox.setVisibility(GONE);
        placingBar.addView(styleBox, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        margin(styleBox, dp(4), 0, 0, 0);
        TextView cancel = button("Cancel", 14);
        cancel.setPadding(dp(14), 0, dp(14), 0);
        cancel.setOnClickListener(v -> command("archCancel", null, 0));
        placingBar.addView(cancel, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        margin(cancel, dp(4), 0, 0, 0);
        placingBar.setVisibility(GONE);
        LayoutParams plp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.setMargins(0, dp(4), 0, 0);
        addView(placingBar, plp);
        // A building's materials (wood, steel ...), the chosen one highlighted: a tap picks another.
        matsScroll = new HorizontalScrollView(context);
        matsScroll.setHorizontalScrollBarEnabled(false);
        matsRow = new LinearLayout(context);
        matsRow.setPadding(0, dp(4), 0, 0);
        matsScroll.addView(matsRow);
        matsScroll.setVisibility(GONE);
        addView(matsScroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Commands of the selection.
        FrameLayout middle = new FrameLayout(context);
        middle.setBackground(rounded(PANEL, dp(8)));
        ScrollView scroll = new ScrollView(context);
        gizmos = new FlowLayout(context, dp(6));
        gizmos.setPadding(dp(6), dp(6), dp(6), dp(6));
        scroll.addView(gizmos);
        middle.addView(scroll);
        gizmoScroll = scroll;
        status = text("Waiting for the game…", 14, DIM);
        status.setGravity(Gravity.CENTER);
        middle.addView(status, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // The architect: categories on the left, their designators on the right.
        archPanel = new LinearLayout(context) {
            // The categories take what the tiles leave: as many whole columns of tiles as fit (the
            // categories at least 110 dp wide: four columns on the Thor), and no empty strip right of the tiles.
            @Override protected void onMeasure(int wSpec, int hSpec) {
                int total = MeasureSpec.getSize(wSpec) - getPaddingLeft() - getPaddingRight();
                int tile = dp(TILE_W), gap = dp(6), pad = dp(6), minCat = dp(110);
                int cols = Math.max(1, (total - minCat - pad + gap) / (tile + gap));
                int items = pad + cols * tile + (cols - 1) * gap;
                View cat = getChildAt(0);
                if (cat != null) cat.getLayoutParams().width = Math.max(minCat, total - items);
                super.onMeasure(wSpec, hSpec);
            }
        };
        archPanel.setOrientation(HORIZONTAL);
        archPanel.setPadding(dp(6), dp(6), dp(6), dp(6));
        ScrollView catScroll = new ScrollView(context);
        archCats = new LinearLayout(context);
        archCats.setOrientation(VERTICAL);
        catScroll.addView(archCats);
        archPanel.addView(catScroll, new LayoutParams(dp(110), ViewGroup.LayoutParams.MATCH_PARENT));
        ScrollView itemScroll = new ScrollView(context);
        archItems = new FlowLayout(context, dp(6));
        archItems.setPadding(dp(6), 0, 0, 0);
        itemScroll.addView(archItems);
        archPanel.addView(itemScroll, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        archPanel.setVisibility(GONE);
        middle.addView(archPanel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        homeView = new DualPanelView(context, client);
        homeView.setIconBinder((iv, id, tint) -> bindIcon(iv, null, id, tint));
        homeView.setVisibility(GONE);
        middle.addView(homeView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panelView = new DualPanelView(context, client);
        panelView.setIconBinder((iv, id, tint) -> bindIcon(iv, null, id, tint));
        panelView.setVisibility(GONE);
        middle.addView(panelView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // One colonist selected: their commands in one row, their info (needs, skills, health) below.
        pawnBox = new LinearLayout(context);
        pawnBox.setOrientation(VERTICAL);
        HorizontalScrollView strip = new HorizontalScrollView(context);
        strip.setHorizontalScrollBarEnabled(false);
        gizmoRow = new LinearLayout(context);
        gizmoRow.setPadding(dp(6), dp(6), dp(6), dp(4));
        strip.addView(gizmoRow);
        pawnBox.addView(strip, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(TILE_H + 10)));
        infoHost = new FrameLayout(context);
        pawnBox.addView(infoHost, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        storeView = new DualStorageView(context, client);   // a stockpile, a shelf: what it stores
        storeView.setVisibility(GONE);
        infoHost.addView(storeView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        billsView = new DualBillsView(context, client, (iv, id, tint) -> bindIcon(iv, null, id, tint));   // a work table's bills
        billsView.setVisibility(GONE);
        infoHost.addView(billsView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pawnBox.setVisibility(GONE);
        this.middle = middle;
        middle.addView(pawnBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // A float menu of the game (stage 2): its options as a list over the commands.
        menuPanel = new LinearLayout(context);
        menuPanel.setOrientation(VERTICAL);
        menuPanel.setBackground(rounded(PANEL, dp(8)));
        menuPanel.setPadding(dp(6), dp(6), dp(6), dp(6));
        menuPanel.setClickable(true);   // taps on the panel do not reach the commands underneath
        LinearLayout menuHead = new LinearLayout(context);
        menuHead.setOrientation(HORIZONTAL);
        menuHead.setGravity(Gravity.CENTER_VERTICAL);
        menuTitle = text("", 15, TEXT);
        menuTitle.setTypeface(Typeface.DEFAULT_BOLD);
        menuTitle.setSingleLine(true);
        menuTitle.setEllipsize(TextUtils.TruncateAt.END);
        menuTitle.setPadding(dp(6), 0, dp(6), 0);
        menuHead.addView(menuTitle, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView menuClose = button("Close", 14);
        menuCloseButton = menuClose;
        menuClose.setPadding(dp(16), 0, dp(16), 0);
        // A dialog is not closed from here: "Show on top" hands it back to the top screen.
        menuClose.setOnClickListener(v -> command(menuIsDialog ? "dialogTop" : "menuClose", "id", menuId));
        menuHead.addView(menuClose, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        menuPanel.addView(menuHead);
        ScrollView menuScroll = new ScrollView(context);
        menuList = new LinearLayout(context);
        menuList.setOrientation(VERTICAL);
        menuScroll.addView(menuList);
        LayoutParams slp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.setMargins(0, dp(6), 0, 0);
        menuPanel.addView(menuScroll, slp);
        menuPanel.setVisibility(GONE);
        middle.addView(menuPanel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        settingsPanel = buildSettings(context);
        gameMenu = buildGameMenu(context);
        middle.addView(gameMenu, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        middle.addView(settingsPanel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LayoutParams mlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        mlp.setMargins(0, dp(4), 0, dp(6));
        addView(middle, mlp);

        // Main tabs.
        HorizontalScrollView tabScroll = new HorizontalScrollView(context);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabs = new LinearLayout(context);
        tabs.setOrientation(HORIZONTAL);
        tabScroll.addView(tabs);
        addView(tabScroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        render(null);
    }

    @Override public void onConnection(boolean connected) {
        // The game side numbers icons anew for each connection.
        icons.clear(); noIcon.clear(); requested.clear(); waiting.clear();
        lastGizmosKey = lastArchKey = null;
        panelView.reset();
        homeView.reset();
        if (!connected) render(null);
    }

    @Override public void onState(JSONObject state) {
        render(state);
    }

    private void render(JSONObject s) {
        boolean inGame = s != null && s.optBoolean("inGame");
        version = s != null ? s.optInt("v") : 0;
        status.setVisibility(inGame ? GONE : VISIBLE);
        status.setText(s == null ? "Waiting for the game…" : "Start or load a colony");

        // Speed: the active one highlighted (paused shows on the pause button).
        int speed = s != null ? s.optInt("speed", -1) : -1;
        boolean paused = s != null && (s.optBoolean("paused") || speed == 0);
        for (int i = 0; i < speedRow.getChildCount(); i++) {
            boolean on = i == 0 ? paused : (!paused && speed == i);
            speedRow.getChildAt(i).setBackground(rounded(on ? ACTIVE : BUTTON, dp(6)));
        }

        JSONObject sel = s != null ? s.optJSONObject("sel") : null;
        int count = sel != null ? sel.optInt("count") : 0;
        selLabel.setText(count > 0 ? sel.optString("label") : "");
        deselect.setVisibility(count > 0 ? VISIBLE : GONE);
        boolean pawn = sel != null && sel.optBoolean("pawn");
        // Something newly selected (on the map, with X ...): the Architect or a tab open down here
        // closes, so the selection's view shows.
        String selKey = inGame && count > 0 ? count + "|" + sel.optString("label") : null;
        if (selKey != null && !selKey.equals(lastSelKey) && (archMode || panelMode != null)) {
            if (archMode) { archMode = false; sendArch(); }
            if (panelMode != null) { panelMode = null; sendPanel(); }
            lastTabsKey = null;
        }
        lastSelKey = selKey;
        pawnMode = inGame && pawn && count == 1 && !archMode && panelMode == null;
        JSONObject store = inGame && count == 1 && sel != null ? s.optJSONObject("store") : null;
        boolean wasStore = storeMode;
        storeMode = !pawnMode && store != null && !archMode && panelMode == null;
        JSONObject bills = inGame && count == 1 && sel != null ? s.optJSONObject("bills") : null;
        billsMode = !pawnMode && !storeMode && bills != null && !archMode && panelMode == null;
        rowMode = pawnMode || storeMode || billsMode;
        if (billsMode && !selKey.equals(lastBillsKey)) billsView.reset();
        lastBillsKey = billsMode ? selKey : null;
        if (billsMode) billsView.render(bills);
        billsView.setVisibility(billsMode ? VISIBLE : GONE);
        if (storeMode && !wasStore) storeView.reset();
        if (storeMode) storeView.render(store);
        storeView.setVisibility(storeMode ? VISIBLE : GONE);
        infoButton.setVisibility(GONE);   // the info shows with the selection (pawnMode)
        infoButton.setBackground(rounded(INFO.equals(panelMode) ? ACTIVE : BUTTON, dp(6)));
        String info = sel != null ? sel.optString("info", "") : "";
        selInfo.setText(info);
        // Name and summary only on the selection's own screen: a tab or the Architect gets the room.
        boolean tabOpen = archMode || panelMode != null;
        selLabel.setVisibility(count > 0 && !tabOpen ? VISIBLE : GONE);
        selInfo.setVisibility(info.isEmpty() || rowMode || tabOpen ? GONE : VISIBLE);

        renderGizmos(s != null && inGame ? s.optJSONArray("gizmos") : null);
        renderTabs(s != null && inGame ? s.optJSONArray("tabs") : null);
        JSONObject menu = s != null ? s.optJSONObject("menu") : null;
        JSONObject dialog = s != null ? s.optJSONObject("dialog") : null;
        renderMenu(menu != null ? menu : dialog, menu == null && dialog != null);
        renderPlacing(s != null && inGame ? s.optJSONObject("placing") : null);
        JSONObject arch = s != null && inGame && archMode ? s.optJSONObject("arch") : null;
        if (inGame && archMode && arch == null) sendArch();   // the game side restarted: tell it again
        renderArch(arch);
        boolean showArch = inGame && archMode;
        archPanel.setVisibility(showArch ? VISIBLE : GONE);

        JSONArray tabsNative = s != null ? s.optJSONArray("panels") : null;
        panelTabs.clear();
        if (tabsNative != null) for (int i = 0; i < tabsNative.length(); i++) panelTabs.add(tabsNative.optString(i));
        String wantPanel = !inGame ? null : panelMode != null ? panelMode : pawnMode ? INFO : null;
        boolean showPanel = wantPanel != null;
        JSONObject panel = showPanel ? s.optJSONObject("panel") : null;
        if (showPanel && (panel == null || !wantPanel.equals(panel.optString("id")))) { sendPanelId(wantPanel); panel = null; }
        else if (!showPanel && requestedPanel != null) sendPanelId(null);
        placePanel(pawnMode);
        pawnBox.setVisibility(rowMode ? VISIBLE : GONE);
        if (showPanel) panelView.render(panel);
        panelView.setVisibility(showPanel ? VISIBLE : GONE);
        // Nothing selected and no window: the colony's letters, alerts and resources.
        JSONObject home = s != null ? s.optJSONObject("home") : null;
        if (home != null) canSave = home.optBoolean("canSave", true);
        if (home != null && home.has("msgN")) {
            msgN = home.optInt("msgN");
            if (seenMsgN < 0 || seenMsgN > msgN || MSGS.equals(panelMode)) seenMsgN = msgN;   // a new game: from here
        }
        String[] viewIds = { MSGS, WEATHER, OVERLAYS };
        for (int i = 0; i < viewButtons.length; i++) {
            boolean open = viewIds[i].equals(panelMode);
            boolean unread = i == 0 && msgN > seenMsgN;
            viewButtons[i].setBackground(rounded(open ? ACTIVE : unread ? UNREAD : BUTTON, dp(6)));
            viewButtons[i].setVisibility(inGame ? VISIBLE : INVISIBLE);
        }
        boolean showHome = inGame && !showArch && !showPanel && count == 0 && home != null;
        if (showHome) homeView.render(home);
        homeView.setVisibility(showHome ? VISIBLE : GONE);
        gizmoScroll.setVisibility(showArch || showPanel || showHome || rowMode ? GONE : VISIBLE);
    }

    private void setPanelMode(String id) {
        panelMode = id;
        if (id != null && archMode) { archMode = false; sendArch(); }
        lastTabsKey = null;
        sendPanel();
        render(client.lastState());
    }

    private void sendPanel() { sendPanelId(panelMode); }

    private void sendPanelId(String id) {
        requestedPanel = id;
        JSONObject c = DualUiClient.obj("c", "panel");
        try { c.put("id", id != null ? id : JSONObject.NULL); } catch (JSONException ignored) {}
        client.sendCommand(c);
    }

    /** The panel view: below the command row for a selected colonist, else over the whole middle. */
    private void placePanel(boolean inPawnBox) {
        ViewGroup want = inPawnBox ? infoHost : middle;
        if (panelView.getParent() == want) return;
        ((ViewGroup) panelView.getParent()).removeView(panelView);
        if (inPawnBox) infoHost.addView(panelView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        else middle.addView(panelView, middle.indexOfChild(pawnBox), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panelView.reset();
    }

    private void setArchMode(boolean on) {
        archMode = on;
        if (on && panelMode != null) { panelMode = null; sendPanel(); }
        lastTabsKey = null;   // the Architect tab's highlight
        sendArch();
        render(client.lastState());
    }

    private void sendArch() {
        JSONObject c = DualUiClient.obj("c", "arch");
        try {
            c.put("open", archMode);
            if (archCat != null) c.put("cat", archCat);
        } catch (JSONException ignored) {}
        client.sendCommand(c);
    }

    private void renderPlacing(JSONObject p) {
        placingBar.setVisibility(p != null ? VISIBLE : GONE);
        if (p == null) { matsScroll.setVisibility(GONE); lastMatsKey = null; return; }
        placingLabel.setText(p.optString("label"));
        int ic = p.optInt("ic", -1);
        placingIcon.clearColorFilter();
        placingIcon.setImageDrawable(null);
        placingIcon.setVisibility(ic >= 0 && !noIcon.contains(ic) ? VISIBLE : GONE);
        if (ic >= 0 && !noIcon.contains(ic)) bindIcon(placingIcon, null, ic, p.optInt("tint", 0));
        int rot = p.optBoolean("rot") ? VISIBLE : GONE;
        rotLeft.setVisibility(rot);
        rotRight.setVisibility(rot);
        JSONArray mats = p.optJSONArray("mats");
        matsScroll.setVisibility(mats != null && mats.length() > 0 ? VISIBLE : GONE);
        String matsKey = String.valueOf(mats);
        if (mats != null && !matsKey.equals(lastMatsKey)) {
            lastMatsKey = matsKey;
            matsRow.removeAllViews();
            for (int i = 0; i < mats.length(); i++) {
                JSONObject m = mats.optJSONObject(i);
                if (m == null) continue;
                final int idx = i;
                LinearLayout chip = new LinearLayout(getContext());
                chip.setGravity(Gravity.CENTER_VERTICAL);
                chip.setPadding(dp(6), 0, dp(10), 0);
                chip.setBackground(rounded(m.optBoolean("on") ? ACTIVE : BUTTON, dp(6)));
                int mic = m.optInt("ic", -1);
                if (mic >= 0 && !noIcon.contains(mic)) {
                    android.widget.ImageView iv = new android.widget.ImageView(getContext());
                    iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                    chip.addView(iv, new LayoutParams(dp(30), dp(30)));
                    bindIcon(iv, null, mic, 0);
                }
                TextView t = text(m.optString("l"), 13, TEXT);
                t.setSingleLine(true);
                t.setPadding(dp(4), 0, 0, 0);
                chip.addView(t);
                chip.setOnClickListener(v -> command("stuff", "i", idx));
                LayoutParams cl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
                cl.rightMargin = dp(4);
                matsRow.addView(chip, cl);
            }
        }
        JSONObject style = p.optJSONObject("style");
        styleBox.setVisibility(style != null ? VISIBLE : GONE);
        if (style != null) {
            styleLabel.setText(style.optString("l"));
            int sic = style.optInt("ic", -1);
            styleIcon.setVisibility(sic >= 0 && !noIcon.contains(sic) ? VISIBLE : GONE);
            if (sic >= 0 && !noIcon.contains(sic) && sic != lastStyleIc) {
                styleIcon.setImageDrawable(null);
                bindIcon(styleIcon, null, sic, 0);
                lastStyleIc = sic;
            }
        }
    }

    private void renderArch(JSONObject arch) {
        if (arch == null) return;
        archCat = arch.optString("cat", archCat);
        JSONArray cats = arch.optJSONArray("cats");
        String catsKey = (cats != null ? cats.toString() : "") + "|" + archCat;
        if (!catsKey.equals(lastCatsKey)) {
            lastCatsKey = catsKey;
            archCats.removeAllViews();
            if (cats != null) for (int i = 0; i < cats.length(); i++) {
                JSONObject c = cats.optJSONObject(i);
                if (c == null) continue;
                final String id = c.optString("id");
                TextView b = button(c.optString("label"), 14);
                b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                b.setPadding(dp(8), 0, dp(4), 0);
                b.setMaxLines(2);   // a long name wraps in the narrower column
                b.setEllipsize(TextUtils.TruncateAt.END);
                b.setBackground(rounded(id.equals(archCat) ? ACTIVE : BUTTON, dp(6)));
                b.setOnClickListener(x -> { archCat = id; sendArch(); });
                archCats.addView(b, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
                margin(b, 0, 0, 0, dp(4));
            }
        }
        JSONArray items = arch.optJSONArray("items");
        String key = items != null ? items.toString() : "";
        if (key.equals(lastArchKey)) return;
        lastArchKey = key;
        archItems.removeAllViews();
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject g = items.optJSONObject(i);
            if (g != null) archItems.addView(tile(g, "archPick"), new ViewGroup.LayoutParams(dp(TILE_W), dp(TILE_H)));
        }
    }

    private void renderMenu(JSONObject menu, boolean dialog) {
        String key = menu != null ? dialog + menu.toString() : "";
        if (key.equals(lastMenuKey)) return;
        lastMenuKey = key;
        menuList.removeAllViews();
        if (menu == null) { menuPanel.setVisibility(GONE); return; }
        menuIsDialog = dialog;
        menuCloseButton.setText(dialog ? "Show on top" : "Close");
        menuId = menu.optInt("id");
        String title = menu.optString("title", "");
        menuTitle.setText(title.isEmpty() ? (dialog ? "Message" : "Choose") : title);
        String body = menu.optString("text", "");
        if (!body.isEmpty()) {
            TextView t = text(body, 14, TEXT);
            t.setPadding(dp(6), dp(4), dp(6), dp(10));
            menuList.addView(t, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        JSONArray opts = menu.optJSONArray("opts");
        if (opts != null) for (int i = 0; i < opts.length(); i++) {
            JSONObject o = opts.optJSONObject(i);
            if (o == null) continue;
            final int index = o.optInt("i");
            final boolean disabled = o.optBoolean("d");
            final String reason = o.optString("r", "");
            TextView b = button(o.optString("l"), 15);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setPadding(dp(14), dp(8), dp(14), dp(8));
            b.setMinHeight(dp(52));
            if (disabled) b.setAlpha(0.45f);
            b.setOnClickListener(x -> {
                if (disabled) { toast(reason.isEmpty() ? ((TextView) x).getText().toString() : reason); return; }
                JSONObject c = DualUiClient.obj("c", dialog ? "dialogPick" : "menuPick");
                try { c.put("id", menuId).put("i", index); } catch (JSONException ignored) {}
                client.sendCommand(c);
            });
            menuList.addView(b, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            margin(b, 0, 0, 0, dp(6));
        }
        menuPanel.setVisibility(VISIBLE);
    }

    private void renderGizmos(JSONArray list) {
        String key = rowMode + (list != null ? list.toString() : "");   // unchanged commands keep their buttons
        if (key.equals(lastGizmosKey)) return;
        lastGizmosKey = key;
        gizmos.removeAllViews();
        gizmoRow.removeAllViews();
        if (list == null) return;
        for (int i = 0; i < list.length(); i++) {
            JSONObject g = list.optJSONObject(i);
            if (g == null) continue;
            if (rowMode) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(TILE_W), dp(TILE_H));
                lp.rightMargin = dp(6);
                gizmoRow.addView(tile(g, "gizmo"), lp);
            } else gizmos.addView(tile(g, "gizmo"), new ViewGroup.LayoutParams(dp(TILE_W), dp(TILE_H)));
        }
    }

    private void renderTabs(JSONArray list) {
        String key = (list != null ? list.toString() : "") + archMode + panelMode + panelTabs;
        if (key.equals(lastTabsKey)) return;
        lastTabsKey = key;
        tabs.removeAllViews();
        if (list == null) return;
        for (int i = 0; i < list.length(); i++) {
            JSONObject t = list.optJSONObject(i);
            if (t == null) continue;
            final String id = t.optString("id");
            if ("Menu".equals(id)) continue;   // Esc (top right) opens the same menu down here
            TextView b = button(t.optString("label"), 13);
            b.setSingleLine(true);
            b.setPadding(dp(14), 0, dp(14), 0);
            boolean active = ARCHITECT.equals(id) ? archMode : panelTabs.contains(id) ? id.equals(panelMode) : t.optBoolean("active");
            b.setBackground(rounded(active ? ACTIVE : BUTTON, dp(6)));
            if (t.optBoolean("disabled")) b.setAlpha(0.4f);
            b.setOnClickListener(x -> {
                if (ARCHITECT.equals(id)) { setArchMode(!archMode); return; }
                if (panelTabs.contains(id)) { setPanelMode(id.equals(panelMode) ? null : id); return; }
                if (archMode) setArchMode(false);
                if (panelMode != null) setPanelMode(null);
                JSONObject c = DualUiClient.obj("c", "tab");
                try { c.put("id", id); } catch (JSONException ignored) {}
                client.sendCommand(c);
            });
            tabs.addView(b, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            margin(b, 0, 0, dp(4), 0);
        }
    }

    // ------------------------------------------------------------------ command tiles and icons

    private static final int TILE_W = 92, TILE_H = 104;
    private final android.util.SparseArray<android.graphics.Bitmap> icons = new android.util.SparseArray<>();
    private final java.util.Set<Integer> noIcon = new java.util.HashSet<>(), requested = new java.util.HashSet<>();
    private final java.util.Map<Integer, java.util.List<android.widget.ImageView>> waiting = new java.util.HashMap<>();

    /** A command as the game draws it: its icon, the label under it; a tap sends {@code cmd} with its index. */
    private View tile(JSONObject g, String cmd) {
        final String label = g.optString("label");
        int n = g.optInt("n", 1);
        final boolean disabled = g.optBoolean("disabled");
        final int index = g.optInt("i");
        final String reason = g.optString("reason", "");
        final String desc = g.optString("desc", "");
        int bg = BUTTON;
        if (g.has("toggle")) bg = g.optBoolean("toggle") ? TOGGLE_ON : TOGGLE_OFF;

        LinearLayout t = new LinearLayout(getContext());
        t.setOrientation(VERTICAL);
        t.setBackground(rounded(bg, dp(6)));
        t.setPadding(dp(3), dp(4), dp(3), dp(3));
        t.setClickable(true);
        android.widget.ImageView iv = new android.widget.ImageView(getContext());
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        t.addView(iv, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        TextView tv = text(n > 1 ? label + " ×" + n : label, 11, TEXT);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(tv, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int ic = g.optInt("ic", -1);
        if (ic < 0 || noIcon.contains(ic)) textOnly(iv, tv);
        else bindIcon(iv, tv, ic, g.optInt("tint", 0));
        if (disabled) t.setAlpha(0.4f);
        t.setOnClickListener(x -> {
            if (disabled) { toast(!reason.isEmpty() ? reason : label); return; }
            JSONObject c = DualUiClient.obj("c", cmd);
            try { c.put("i", index).put("v", version); } catch (JSONException ignored) {}   // the latest state: same commands
            client.sendCommand(c);
        });
        t.setOnLongClickListener(x -> { toast(!desc.isEmpty() ? desc : label); return true; });
        return t;
    }

    private void textOnly(android.widget.ImageView iv, TextView tv) {
        iv.setVisibility(GONE);
        tv.setMaxLines(4);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setLayoutParams(new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void bindIcon(android.widget.ImageView iv, TextView tv, int id, int tint) {
        iv.setTag(tv);
        if (tint != 0 && (tint & 0xFFFFFF) != 0xFFFFFF)
            iv.setColorFilter(tint | 0xFF000000, android.graphics.PorterDuff.Mode.MULTIPLY);
        android.graphics.Bitmap b = icons.get(id);
        if (b != null) { iv.setImageBitmap(b); return; }
        java.util.List<android.widget.ImageView> list = waiting.get(id);
        if (list == null) waiting.put(id, list = new java.util.ArrayList<>());
        list.add(iv);
        if (requested.add(id)) {
            JSONObject c = DualUiClient.obj("c", "icon");
            try { c.put("id", id); } catch (JSONException ignored) {}
            client.sendCommand(c);
        }
    }

    @Override public void onIcon(int id, android.graphics.Bitmap icon) {
        if (icon != null) icons.put(id, icon); else noIcon.add(id);
        java.util.List<android.widget.ImageView> list = waiting.remove(id);
        if (list == null) return;
        for (android.widget.ImageView iv : list) {
            if (icon != null) iv.setImageBitmap(icon);
            else if (iv.getTag() instanceof TextView) textOnly(iv, (TextView) iv.getTag());
        }
    }

    // ------------------------------------------------------------------ helpers

    private void command(String c, String key, int value) {
        JSONObject o = DualUiClient.obj("c", c);
        if (key != null) try { o.put(key, value); } catch (JSONException ignored) {}
        client.sendCommand(o);
    }

    private void toast(String s) {
        Toast.makeText(getContext(), s, Toast.LENGTH_LONG).show();
    }

    private TextView button(String label, int sp) {
        TextView b = text(label, sp, TEXT);
        b.setGravity(Gravity.CENTER);
        b.setBackground(rounded(BUTTON, dp(6)));
        b.setPadding(dp(4), dp(2), dp(4), dp(2));
        b.setClickable(true);
        b.setFocusable(false);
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

    private static void margin(View v, int l, int t, int r, int b) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof MarginLayoutParams) ((MarginLayoutParams) lp).setMargins(l, t, r, b);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Children left to right, wrapping into rows (all children the same size in stage 1). */
    /** The top row's view icons, drawn (the device font lacks ✉ and ▦): 0 messages, 1 weather, 2 overlays. */
    static final class Glyph extends android.graphics.drawable.Drawable {
        private final int kind;
        private final float u;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        Glyph(int kind, float unit) {
            this.kind = kind;
            this.u = unit;
            paint.setColor(TEXT);
            paint.setStrokeWidth(1.8f * unit);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        }

        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.Rect b = getBounds();
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            if (kind == 0) {            // envelope
                float w = 9 * u, h = 6.5f * u;
                c.drawRoundRect(cx - w, cy - h, cx + w, cy + h, 1.5f * u, 1.5f * u, paint);
                android.graphics.Path p = new android.graphics.Path();
                p.moveTo(cx - w + u, cy - h + u);
                p.lineTo(cx, cy + 0.5f * u);
                p.lineTo(cx + w - u, cy - h + u);
                c.drawPath(p, paint);
            } else if (kind == 1) {     // sun
                paint.setStyle(android.graphics.Paint.Style.FILL);
                c.drawCircle(cx, cy, 4.2f * u, paint);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    float cs = (float) Math.cos(a), sn = (float) Math.sin(a);
                    c.drawLine(cx + cs * 6.5f * u, cy + sn * 6.5f * u, cx + cs * 9.5f * u, cy + sn * 9.5f * u, paint);
                }
            } else {                    // stacked layers
                for (int i = 0; i < 3; i++) {
                    float y = cy - 5 * u + i * 5 * u;
                    android.graphics.Path p = new android.graphics.Path();
                    p.moveTo(cx - 9 * u, y);
                    p.lineTo(cx, y - 4 * u);
                    p.lineTo(cx + 9 * u, y);
                    p.lineTo(cx, y + 4 * u);
                    p.close();
                    c.drawPath(p, paint);
                }
            }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static final class FlowLayout extends ViewGroup {
        private final int gap;

        FlowLayout(Context c, int gap) { super(c); this.gap = gap; }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            int width = MeasureSpec.getSize(wSpec);
            int x = getPaddingLeft(), y = getPaddingTop(), rowH = 0;
            int right = width - getPaddingRight();
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                LayoutParams lp = c.getLayoutParams();
                c.measure(MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY));
                if (x + c.getMeasuredWidth() > right && x > getPaddingLeft()) { x = getPaddingLeft(); y += rowH + gap; rowH = 0; }
                x += c.getMeasuredWidth() + gap;
                rowH = Math.max(rowH, c.getMeasuredHeight());
            }
            setMeasuredDimension(width, y + rowH + getPaddingBottom());
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int x = getPaddingLeft(), y = getPaddingTop(), rowH = 0;
            int right = r - l - getPaddingRight();
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x + cw > right && x > getPaddingLeft()) { x = getPaddingLeft(); y += rowH + gap; rowH = 0; }
                c.layout(x, y, x + cw, y + ch);
                x += cw + gap;
                rowH = Math.max(rowH, ch);
            }
        }
    }
}
