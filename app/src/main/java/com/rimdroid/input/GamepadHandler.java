package com.rimdroid.input;

import android.app.Activity;
import android.view.Choreographer;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.util.EnumSet;

/**
 * Physical gamepad support. RimWorld is a mouse+keyboard game (Unity, no native controller
 * support), so a gamepad cannot send joystick events the game would understand. Instead we map
 * the controller onto RimDroid's existing MNK injection: the same {@link InputControlsView} cursor
 * + {@link Binding} actions used by the on-screen controls.
 *
 * LOGICAL→action mapping (the physical→logical remap lives in GamepadMapping / the mapper UI); the
 * face buttons and triggers follow the layout chosen in GamepadTuning:
 *   - Right stick    -> move the cursor (analog, per-frame; speed, acceleration and deadzone tunable)
 *   - Left stick     -> camera pan (held W/A/S/D)
 *   - RB / LB        -> zoom in / out (mouse wheel, pulsed while held)
 *   - classic:  A -> left click (a toggle while dragging walls, floors, zones)   B -> back
 *               X -> the next colonist   R3 -> right click (orders)   Y -> next tab
 *               Select (the Thor's Option) / Guide -> pause
 *               LT / RT -> rotate (Q / E) while placing, else game speed down / up
 *               L3 -> Shift   Start -> menu
 *   - triggers: RT -> left click  LT -> right click  A -> Enter  B -> Escape  X -> Tab  Y -> pause
 *               Start/Select -> Escape
 *   - triggers layout: L3 -> Q (rotate)   R3 -> Shift
 *   - D-pad          -> time controls: Left=speed1, Up=speed2, Right=speed3, Down=pause (Space)
 *
 * "Back" and "menu" go first to {@link Actions} when set (the second screen's own UI closes what is
 * open there, or opens its menu); unhandled, they are Escape.
 *
 * RimWorld's speed keys 1/2/3 may be unbound by default — set them in Options -> Keyboard if needed.
 *
 * Analog inputs need a per-frame loop (a held stick must keep moving the cursor / panning, but
 * Android only delivers a MotionEvent on change), so everything is driven from a Choreographer
 * frame callback that reads the latest state. To let several physical sources drive the same action
 * without fighting (e.g. left click from RT or the R2 keycode; D-pad as HAT axes OR keycodes), the
 * frame loop is the single source of truth: onKey/onMotion only record raw state, and applyFrame()
 * OR-combines it into edge-triggered presses.
 */
public class GamepadHandler {

    // --- tunables ---
    private static final float CAM_THRESHOLD = 0.50f;  // left-stick deflection to start a camera arrow
    private static final float TRIG_THRESH   = 0.30f;  // analog trigger press to count as a click
    private static final float CURSOR_PX_PER_SEC = 1400f;  // cursor speed at full deflection (screen px/s)
    private static final float ZOOM_INTERVAL = 0.09f;  // seconds between zoom notches while a bumper is held

    private final Activity activity;
    private final InputControlsView controls;

    // latest analog state (written by onMotion, read by the frame loop)
    private float rsX, rsY;     // right stick -> cursor
    private float lsX, lsY;     // left stick  -> camera
    private float lt, rt;       // triggers
    private float hatX, hatY;   // D-pad as HAT axes

    // raw button state (written by onKey)
    private boolean bA, bB, bX, bY, bL1, bR1, bL2, bR2, bStart, bSelect, bL3, bR3;
    private boolean dUp, dDown, dLeft, dRight;   // D-pad as keycodes

    private final EnumSet<Binding> held = EnumSet.noneOf(Binding.class);
    private float zoomAccum;
    // rising-edge memory for tap actions (pause / speeds / tab)
    private boolean ePause, eSpeed1, eSpeed2, eSpeed3;

    private boolean ePause2, eBack, eMenu, eTab;
    private float accelT;   // seconds the cursor stick has been pushed far

    /** The second screen's UI: whether it took "back" / "menu" (else they are Escape), and what the
     *  game is doing, for the buttons whose meaning depends on it. */
    public interface Actions {
        boolean back();
        boolean menu();
        /** A designator is being placed (LT/RT rotate then, else they change the speed). */
        default boolean placing() { return false; }
        /** The designator being placed is dragged (walls, floors, zones): A starts and ends the drag. */
        default boolean dragPlacing() { return false; }
        /** Something that takes orders is selected (X is a right click then, else the next colonist). */
        default boolean ordersTarget() { return true; }
        /** One game speed step; false if not handled. */
        default boolean speedStep(int d) { return false; }
        /** Select the next colonist; false if not handled. */
        default boolean nextColonist() { return false; }
        /** Y: the next tab of the second screen. False: tap Space (pause) instead. */
        default boolean nextTab() { return false; }
        /** B during a drag: drop the designator in the game. False: not possible (Escape instead). */
        default boolean cancelPlacing() { return false; }
        /** Pause / resume. False: tap Space. */
        default boolean pause() { return false; }
    }
    private boolean bGuide, eGuide;
    private float aCancelT;
    private boolean aLatched, aEnding, eA, eX, xOrders, eLT, eRT, eR3, r3Orders;
    private Actions actions;
    public void setActions(Actions a) { actions = a; }

    private boolean running;
    private long lastFrameNs;

    public GamepadHandler(Activity activity, InputControlsView controls) {
        this.activity = activity;
        this.controls = controls;
        GamepadMapping.load(activity);   // physical→logical button remap (from the mapper UI), identity by default
        GamepadTuning.prefs(activity);
    }

    // ============================= lifecycle =============================

    /** Pause / resume: Select (the Thor's Option button) and Guide, in the classic layout. */
    public void pauseNow() {
        if (actions == null || !actions.pause()) controls.tapCursor(Binding.KEY_SPACE);
    }

    /** Start the per-frame analog loop. Call from Activity.onResume (UI thread). */
    public void start() {
        if (running) return;
        running = true;
        lastFrameNs = 0;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    /** Stop the loop and release anything currently held. Call from Activity.onPause. */
    public void stop() {
        if (!running) return;
        running = false;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
        for (Binding b : EnumSet.copyOf(held)) setHeld(b, false);   // unstick everything
        rsX = rsY = lsX = lsY = lt = rt = hatX = hatY = 0;
        bA = bB = bX = bY = bL1 = bR1 = bL2 = bR2 = bStart = bSelect = bL3 = bR3 = false;
        dUp = dDown = dLeft = dRight = false;
        ePause = eSpeed1 = eSpeed2 = eSpeed3 = false;
        ePause2 = eBack = eMenu = eTab = false;
        bGuide = eGuide = false;
        aCancelT = 0f;
        aLatched = aEnding = eA = eX = xOrders = eLT = eRT = eR3 = r3Orders = false;
        accelT = 0;
    }

    // ============================= input events =============================

    /** @return true if this key was a gamepad button we consumed. */
    public boolean onKey(KeyEvent e) {
        if (!isFromGamepad(e.getSource())) return false;
        if (e.getRepeatCount() > 0) return true;   // ignore auto-repeat; hold is managed by raw state
        final boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        final int kc = e.getKeyCode();
        // D-pad and triggers-as-keys are handled directly (not part of the remappable logical set).
        switch (kc) {
            case KeyEvent.KEYCODE_DPAD_UP:    dUp = down;    return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:  dDown = down;  return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:  dLeft = down;  return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: dRight = down; return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: return true;
            case KeyEvent.KEYCODE_BUTTON_L2:  bL2 = down;    return true;   // some pads send triggers as keys
            case KeyEvent.KEYCODE_BUTTON_R2:  bR2 = down;    return true;
            case KeyEvent.KEYCODE_BACK:       bB = down;     return true;   // treat as Escape (some pads' B)
        }
        // Face / shoulder / menu / thumb buttons go through the user's physical→logical remap
        // (GamepadMapping), so swapped/“inverted” controllers can be fixed in the mapper UI.
        switch (GamepadMapping.toLogical(kc)) {
            case GamepadMapping.L_A:      bA = down;      return true;   // -> Enter / Accept
            case GamepadMapping.L_B:      bB = down;      return true;   // -> Escape
            case GamepadMapping.L_X:      bX = down;      return true;   // -> Tab / Architect
            case GamepadMapping.L_Y:      bY = down;      return true;   // -> Space / Pause
            case GamepadMapping.L_LB:     bL1 = down;     return true;   // -> zoom out
            case GamepadMapping.L_RB:     bR1 = down;     return true;   // -> zoom in
            case GamepadMapping.L_SELECT: bSelect = down; return true;   // -> Escape
            case GamepadMapping.L_START:  bStart = down;  return true;   // -> Escape
            case GamepadMapping.L_L3:     bL3 = down;     return true;   // -> Q (rotate)
            case GamepadMapping.L_R3:     bR3 = down;     return true;   // -> Shift
            case GamepadMapping.L_GUIDE:  bGuide = down;  return true;   // -> pause (classic)
            default:
                return true;   // swallow other gamepad buttons so they don't trigger focus/back nav
        }
    }

    /** @return true if this was a joystick/gamepad analog motion we consumed. */
    public boolean onMotion(MotionEvent e) {
        if (!isFromGamepad(e.getSource())) return false;
        if (e.getAction() != MotionEvent.ACTION_MOVE) return false;
        rsX  = e.getAxisValue(MotionEvent.AXIS_Z);    // right stick
        rsY  = e.getAxisValue(MotionEvent.AXIS_RZ);
        lsX  = e.getAxisValue(MotionEvent.AXIS_X);    // left stick
        lsY  = e.getAxisValue(MotionEvent.AXIS_Y);
        if (GamepadMapping.swapSticks()) {             // Settings: left stick = cursor, right = camera
            float x = rsX, y = rsY;
            rsX = lsX; rsY = lsY;
            lsX = x;   lsY = y;
        }
        hatX = e.getAxisValue(MotionEvent.AXIS_HAT_X);
        hatY = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        lt = readTrigger(e, true);
        rt = readTrigger(e, false);
        return true;
    }

    /** Read an analog trigger across the axes different controllers use, checking capability first
     *  (getAxisValue returns 0 for unsupported axes). Z/RZ are intentionally excluded — we use them
     *  for the right stick; controllers that put triggers there will need the (later) remap. */
    private static float readTrigger(MotionEvent e, boolean left) {
        android.view.InputDevice d = e.getDevice();
        final int[] axes = left
            ? new int[]{ MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GENERIC_1, MotionEvent.AXIS_GENERIC_3 }
            : new int[]{ MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS,   MotionEvent.AXIS_GENERIC_2, MotionEvent.AXIS_GENERIC_4 };
        final int src = e.getSource();
        for (int ax : axes) {
            if (d == null || d.getMotionRange(ax, src) != null || d.getMotionRange(ax) != null) {
                float v = Math.abs(e.getAxisValue(ax));
                if (v > 1f) v = 1f;
                if (v > 0f) return v;
            }
        }
        return 0f;
    }

    // ============================= per-frame loop =============================

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!running) return;
            float dt = (lastFrameNs == 0) ? (1f / 60f) : (frameTimeNanos - lastFrameNs) / 1e9f;
            lastFrameNs = frameTimeNanos;
            if (dt > 0.1f) dt = 0.1f;   // clamp after a stall
            applyFrame(dt);
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private void applyFrame(float dt) {
        // right stick -> cursor; held far, it speeds up (acceleration) over about a second
        float cx = curve(rsX), cy = curve(rsY);
        float push = (float) Math.hypot(cx, cy);
        if (push > 0.5f) accelT = Math.min(1f, accelT + dt);
        else accelT = Math.max(0f, accelT - dt * 4f);
        float speed = CURSOR_PX_PER_SEC * GamepadTuning.sensitivity * (1f + GamepadTuning.accel * 3f * accelT);
        if (cx != 0f || cy != 0f)
            controls.moveCursorBy(cx * speed * dt, cy * speed * dt);

        // left stick -> camera pan, matching RimWorld's controller profile
        setHeld(Binding.KEY_D, lsX >  CAM_THRESHOLD);
        setHeld(Binding.KEY_A, lsX < -CAM_THRESHOLD);
        setHeld(Binding.KEY_S, lsY >  CAM_THRESHOLD);
        setHeld(Binding.KEY_W, lsY < -CAM_THRESHOLD);

        boolean ltDown = lt > TRIG_THRESH || bL2, rtDown = rt > TRIG_THRESH || bR2;
        if (GamepadTuning.classic) {
            boolean placing = actions != null && actions.placing();
            // A -> select / place. Placing walls, floors or zones: one press starts the drag, the next
            // ends it (no holding A while steering the cursor).
            // The press that ends a drag only releases the button: held on, it would press it again in
            // the same frame, and the game would see no release (nothing designated).
            if (aLatched && !placing) { aLatched = false; aCancelT = 0f; setHeld(Binding.MOUSE_LEFT, false); }
            // B during a drag: the game drops the designator first (through the second screen's
            // bridge); the button stays down until it has, so its release designates nothing.
            if (aCancelT > 0f) {
                aCancelT -= dt;
                if (aCancelT <= 0f && aLatched) { aLatched = false; setHeld(Binding.MOUSE_LEFT, false); }
            }
            if (bA && !eA && aCancelT <= 0f) {
                if (aLatched) { aLatched = false; aEnding = true; setHeld(Binding.MOUSE_LEFT, false); }
                else if (actions != null && actions.dragPlacing()) { aLatched = true; setHeld(Binding.MOUSE_LEFT, true); }
            }
            if (!bA) aEnding = false;
            eA = bA;
            if (!aLatched && !aEnding) setHeld(Binding.MOUSE_LEFT, bA);
            // X -> the next colonist (without the second screen's UI: a right click);
            // R3 -> orders (right click)
            if (bX && !eX) xOrders = actions == null || !actions.nextColonist();
            eX = bX;
            // R3 only with someone to give orders to: with nothing selected the game opens a menu on top
            if (bR3 && !eR3) r3Orders = actions == null || actions.ordersTarget();
            eR3 = bR3;
            setHeld(Binding.MOUSE_RIGHT, (bX && xOrders) || (bR3 && r3Orders));
            // LT / RT -> rotate while placing, else game speed down / up
            setHeld(Binding.KEY_Q, placing && ltDown);
            setHeld(Binding.KEY_E, placing && rtDown);
            if (!placing && actions != null) {
                if (ltDown && !eLT) actions.speedStep(-1);
                if (rtDown && !eRT) actions.speedStep(1);
            }
            eLT = ltDown;
            eRT = rtDown;
            // Y -> the next tab on the second screen (without it: pause); Option / Guide -> pause
            if (bY && !ePause2 && (actions == null || !actions.nextTab())) controls.tapCursor(Binding.KEY_SPACE);
            ePause2 = bY;
            if (bGuide && !eGuide) pauseNow();
            eGuide = bGuide;
            if (bSelect && !eTab) pauseNow();                      // Select (the Thor's Option) -> pause
            eTab = bSelect;
            if (bB && !eBack) {
                if (aLatched && aCancelT <= 0f) {   // a drag under way: B cancels the placement, nothing is placed
                    if (actions != null && actions.cancelPlacing()) aCancelT = 1.5f;
                    else {   // without the bridge: Escape, and the release a little later
                        controls.tapCursor(Binding.KEY_ESCAPE);
                        aCancelT = 0.3f;
                    }
                } else if (aLatched) {
                    // cancelling already
                } else if (actions == null || !actions.back()) controls.tapCursor(Binding.KEY_ESCAPE);
            }
            eBack = bB;
            if (bStart && !eMenu && (actions == null || !actions.menu())) controls.tapCursor(Binding.KEY_ESCAPE);
            eMenu = bStart;
        } else {
            // clicks on the triggers (RT=left, LT=right), face buttons as RimWorld's controller UI labels them
            setHeld(Binding.MOUSE_LEFT,  rtDown);
            setHeld(Binding.MOUSE_RIGHT, ltDown);
            setHeld(Binding.KEY_ENTER, bA);                        // A -> Accept / first command
            setHeld(Binding.KEY_ESCAPE, bB || bStart || bSelect); // B/Menu -> Back
            setHeld(Binding.KEY_TAB, bX);                          // X -> Architect
            setHeld(Binding.KEY_SPACE, bY);                        // Y -> Pause/resume
            setHeld(Binding.KEY_Q, bL3);                           // L3 -> rotate blueprint
        }
        // Shift (queue orders, add to a selection): R3, or L3 in the classic layout (R3 is orders there)
        setHeld(Binding.KEY_LSHIFT, GamepadTuning.classic ? bL3 : bR3);

        // bumpers -> pulsed zoom (mouse wheel). SCROLL bindings act once per inject.
        zoomAccum += dt;
        if (zoomAccum >= ZOOM_INTERVAL) {
            if (bR1)      { controls.inject(Binding.SCROLL_UP,   true); zoomAccum = 0f; }
            else if (bL1) { controls.inject(Binding.SCROLL_DOWN, true); zoomAccum = 0f; }
            else            zoomAccum = ZOOM_INTERVAL;   // cap so the next press fires promptly
        }

        // D-pad -> time controls (tap on rising edge), via keycodes OR HAT axes.
        boolean dpUp    = dUp    || hatY < -0.5f;
        boolean dpDown  = dDown  || hatY >  0.5f;
        boolean dpLeft  = dLeft  || hatX < -0.5f;
        boolean dpRight = dRight || hatX >  0.5f;
        eSpeed1 = edgeTap(Binding.KEY_1, dpLeft,  eSpeed1);          // D-pad Left  -> speed 1
        eSpeed2 = edgeTap(Binding.KEY_2, dpUp,    eSpeed2);          // D-pad Up    -> speed 2
        eSpeed3 = edgeTap(Binding.KEY_3, dpRight, eSpeed3);          // D-pad Right -> speed 3
        ePause  = edgeTap(Binding.KEY_SPACE, dpDown, ePause);       // D-pad Down  -> pause
    }

    // ============================= helpers =============================

    /** Edge-triggered hold: inject press/release only when the desired state changes. */
    private void setHeld(Binding b, boolean want) {
        boolean cur = held.contains(b);
        if (want && !cur) { held.add(b); controls.inject(b, true); }
        else if (!want && cur) { held.remove(b); controls.inject(b, false); }
    }

    /** Fire a quick tap when {@code want} rises from false to true. Returns the new edge state. */
    private boolean edgeTap(Binding b, boolean want, boolean prev) {
        if (want && !prev) controls.tapCursor(b);
        return want;
    }

    /** Deadzone + light response curve (squared) for precise slow cursor moves. */
    private static float curve(float v) {
        float a = Math.abs(v), dz = GamepadTuning.deadzone;
        if (a < dz) return 0f;
        float n = Math.min(1f, (a - dz) / (1f - dz));   // 0..1 past the deadzone
        return Math.signum(v) * n * n;
    }

    private static boolean isFromGamepad(int source) {
        return (source & InputDevice.SOURCE_GAMEPAD)  == InputDevice.SOURCE_GAMEPAD
            || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            || (source & InputDevice.SOURCE_DPAD)     == InputDevice.SOURCE_DPAD;
    }

    /** Shared launch/activity probe. Require a real analog-capable device so keyboards and
     *  Android TV remotes that merely advertise DPAD do not enable controller UI. */
    public static boolean hasConnectedGamepad() {
        for (int id : InputDevice.getDeviceIds()) {
            try {
                InputDevice device = InputDevice.getDevice(id);
                if (device == null || device.isVirtual()) continue;
                int sources = device.getSources();
                boolean gamepad =
                       (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
                boolean hasMotion = device.getMotionRanges() != null
                        && !device.getMotionRanges().isEmpty();
                if (gamepad && hasMotion) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }
}
