package com.rimdroid.input;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The controller's feel, kept for every game: the button layout and how the cursor stick responds.
 * Read by {@link GamepadHandler} every frame; changed from the second screen's settings.
 *
 * Layouts:
 *  - classic:  A = left click (select, place), B = back, X = next colonist, Y = next tab,
 *              Option (Thor) = pause, R3 = right click (orders), L3 = Shift,
 *              LT / RT = speed, rotate while placing (Q / E), Select = Architect (Tab), Start = menu.
 *  - triggers: the earlier one: RT = left click, LT = right click, A = Enter, B = Escape,
 *              X = Tab, Y = pause.
 */
public final class GamepadTuning {
    public static final String PREFS = "gamepad_tuning";
    public static final String LAYOUT = "layout", SENSITIVITY = "sensitivity", ACCEL = "accel", DEADZONE = "deadzone";
    public static final String CLASSIC = "classic", TRIGGERS = "triggers";

    public static volatile boolean classic = true;
    static volatile float sensitivity = 1f;   // cursor speed multiplier
    static volatile float accel = 0.3f;       // 0..1: how much a held stick speeds the cursor up
    static volatile float deadzone = 0.15f;

    private static SharedPreferences prefs;
    private static final SharedPreferences.OnSharedPreferenceChangeListener LISTENER = (p, k) -> read(p);

    private GamepadTuning() {}

    public static synchronized SharedPreferences prefs(Context c) {
        if (prefs == null) {
            prefs = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            prefs.registerOnSharedPreferenceChangeListener(LISTENER);
            read(prefs);
        }
        return prefs;
    }

    private static void read(SharedPreferences p) {
        classic = !TRIGGERS.equals(p.getString(LAYOUT, CLASSIC));
        sensitivity = p.getInt(SENSITIVITY, 100) / 100f;
        accel = p.getInt(ACCEL, 30) / 100f;
        deadzone = p.getInt(DEADZONE, 15) / 100f;
    }
}
