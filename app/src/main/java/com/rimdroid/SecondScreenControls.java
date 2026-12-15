package com.rimdroid;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.rimdroid.input.InputControlsView;

/**
 * Dual screen (prototype): the on-screen controls on a second display, such as the AYN Thor's lower
 * screen, so the main screen shows the game alone.
 *
 * The controls there are a second {@link InputControlsView} with its own layout. It has no cursor of
 * its own: its sticks, touchpad and buttons drive the main view's cursor (setCursorOwner), so every
 * click and key still reaches the game the way it always did, through InputSink. While the second
 * screen is shown, the main view draws no controls and lets every touch through to the map gestures
 * (tap, drag, pinch, long press).
 *
 * The window on the second screen is not focusable: a touch there must not take the key focus, and
 * with it the built-in gamepad and the keyboard, away from the game on the main screen.
 *
 * Every display Android reports is logged under {@link #TAG}, for finding out how a device presents
 * its screens: adb logcat -s RimDroid/SecondScreen
 */
public final class SecondScreenControls implements DisplayManager.DisplayListener {
    public static final String TAG = "RimDroid/SecondScreen";

    /** Told when the controls move to the second screen or come back to the main one. */
    public interface Listener {
        void onSecondScreenChanged(boolean active);
    }

    private final Activity activity;
    private final InputControlsView mainControls;
    private final String instanceName;
    private final Listener listener;
    private final DisplayManager displays;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ControlsPresentation presentation;
    private boolean started;
    // RimWorld 1.7: the game's UI rebuilt for this screen (DualUiView), the touch controls one tap away.
    private com.rimdroid.dual.DualUiClient nativeUi;
    private Runnable onEscape;
    private boolean showTouchpad;

    /** Show the game's UI (from the 1.7 bridge) instead of the touch controls; call before start(). */
    public void setNativeUi(com.rimdroid.dual.DualUiClient client, Runnable onEscape) {
        this.nativeUi = client;
        this.onEscape = onEscape;
    }

    public SecondScreenControls(Activity activity, InputControlsView mainControls, String instanceName,
                                Listener listener) {
        this.activity = activity;
        this.mainControls = mainControls;
        this.instanceName = instanceName;
        this.listener = listener;
        this.displays = (DisplayManager) activity.getSystemService(Context.DISPLAY_SERVICE);
    }

    /** Whether this instance wants its controls on a second screen (Settings; default on). */
    public static boolean enabledFor(String instanceName) {
        return instanceName != null && new InstanceSettings(instanceName).isSecondScreenControls();
    }

    public boolean isActive() {
        return presentation != null && presentation.isShowing();
    }

    /** The game is visible: show the controls on a second screen, if there is one. */
    public void start() {
        if (started || displays == null) return;
        started = true;
        displays.registerDisplayListener(this, ui);
        logDisplays();
        update();
    }

    /** The game is hidden or gone: the controls leave the second screen. */
    public void stop() {
        if (!started) return;
        started = false;
        if (displays != null) displays.unregisterDisplayListener(this);
        dismiss();
    }

    // ------------------------------------------------------------------ choosing the display

    private int ownDisplayId() {
        try {
            Display d = activity.getDisplay();
            return d != null ? d.getDisplayId() : Display.DEFAULT_DISPLAY;
        } catch (Throwable t) {
            return Display.DEFAULT_DISPLAY;
        }
    }

    /**
     * The display for the controls: one Android offers for presentations first, otherwise any other
     * display that is on. Never the one the game itself is on.
     */
    private Display pickDisplay() {
        int own = ownDisplayId();
        for (Display d : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() != own && d.isValid() && d.getState() != Display.STATE_OFF) return d;
        }
        // Some devices list a built-in second screen without the presentation category.
        for (Display d : displays.getDisplays()) {
            if (d.getDisplayId() != own && d.isValid() && d.getState() != Display.STATE_OFF) return d;
        }
        return null;
    }

    private void update() {
        if (!started) return;
        Display target = pickDisplay();
        if (presentation != null) {
            if (target != null && presentation.getDisplay().getDisplayId() == target.getDisplayId()
                    && presentation.isShowing()) return;
            dismiss();
        }
        if (target == null) {
            Log.i(TAG, "no second display: the controls stay on the main screen");
            return;
        }
        try {
            ControlsPresentation p = new ControlsPresentation(activity, target);
            p.setOnDismissListener(dialog -> {
                if (presentation == p) {
                    presentation = null;
                    notifyChanged(false);
                }
            });
            p.show();
            presentation = p;
            Log.i(TAG, "controls on display " + target.getDisplayId() + " (" + target.getName() + ")");
            notifyChanged(true);
        } catch (WindowManager.InvalidDisplayException | IllegalStateException e) {
            Log.w(TAG, "cannot show the controls on display " + target.getDisplayId(), e);
            presentation = null;
            notifyChanged(false);
        }
    }

    private void dismiss() {
        ControlsPresentation p = presentation;
        presentation = null;
        if (p != null) {
            if (nativeUi != null) nativeUi.setListener(null);
            if (p.controls != null) p.controls.resetAll();   // nothing stays held
            try { p.dismiss(); } catch (Throwable ignored) {}
        }
        notifyChanged(false);
    }

    private boolean lastNotified;

    private void notifyChanged(boolean active) {
        if (active == lastNotified) return;
        lastNotified = active;
        if (listener != null) listener.onSecondScreenChanged(active);
    }

    private void logDisplays() {
        int own = ownDisplayId();
        for (Display d : displays.getDisplays()) {
            android.graphics.Point size = new android.graphics.Point();
            d.getRealSize(size);
            Log.i(TAG, "display " + d.getDisplayId() + (d.getDisplayId() == own ? " (game)" : "")
                    + ": \"" + d.getName() + "\" " + size.x + "x" + size.y
                    + " flags=0x" + Integer.toHexString(d.getFlags())
                    + " state=" + d.getState() + " rotation=" + d.getRotation());
        }
        for (Display d : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION))
            Log.i(TAG, "presentation display: " + d.getDisplayId());
    }

    // ------------------------------------------------------------------ DisplayListener

    @Override public void onDisplayAdded(int displayId) { update(); }

    @Override public void onDisplayRemoved(int displayId) {
        if (presentation != null && presentation.getDisplay().getDisplayId() == displayId) dismiss();
        update();
    }

    @Override public void onDisplayChanged(int displayId) {
        // A screen turned off (the Thor can switch its lower screen off) gives the controls back.
        if (presentation != null && presentation.getDisplay().getDisplayId() == displayId) {
            Display d = displays.getDisplay(displayId);
            if (d == null || d.getState() == Display.STATE_OFF) { dismiss(); update(); }
        } else if (presentation == null) {
            update();
        }
    }

    // ------------------------------------------------------------------ the window

    private final class ControlsPresentation extends Presentation {
        InputControlsView controls;

        ControlsPresentation(Context outer, Display display) {
            super(outer, display);
        }

        @Override protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            // Never the key focus: the gamepad and the keyboard stay with the game.
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            setCancelable(false);   // no Back from here would close it

            FrameLayout root = new FrameLayout(getContext());
            root.setBackgroundColor(0xFF101010);
            controls = new InputControlsView(getContext(), 1f, instanceName, true);
            controls.setCursorOwner(mainControls);
            root.addView(controls, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            if (nativeUi != null) {
                com.rimdroid.dual.DualUiView[] gameUi = new com.rimdroid.dual.DualUiView[1];
                android.widget.TextView back = new android.widget.TextView(getContext());
                Runnable showUi = () -> {
                    showTouchpad = false;
                    controls.resetAll();
                    controls.setVisibility(android.view.View.GONE);
                    back.setVisibility(android.view.View.GONE);
                    gameUi[0].setVisibility(android.view.View.VISIBLE);
                };
                gameUi[0] = new com.rimdroid.dual.DualUiView(getContext(), nativeUi, () -> {
                    showTouchpad = true;
                    gameUi[0].setVisibility(android.view.View.GONE);
                    controls.setVisibility(android.view.View.VISIBLE);
                    back.setVisibility(android.view.View.VISIBLE);
                }, onEscape);
                root.addView(gameUi[0], new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                // From the touch controls back to the game's UI: a small button at the top centre.
                float dp = getContext().getResources().getDisplayMetrics().density;
                back.setText("Game UI");
                back.setTextColor(0xFFE8E8E8);
                back.setTextSize(13);
                back.setGravity(android.view.Gravity.CENTER);
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setColor(0xCC3D6FB6);
                bg.setCornerRadius(8 * dp);
                back.setBackground(bg);
                back.setOnClickListener(v -> showUi.run());
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams((int) (110 * dp), (int) (40 * dp),
                        android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL);
                blp.topMargin = (int) (4 * dp);
                root.addView(back, blp);
                if (showTouchpad) {
                    gameUi[0].setVisibility(android.view.View.GONE);
                } else {
                    controls.setVisibility(android.view.View.GONE);
                    back.setVisibility(android.view.View.GONE);
                }
                nativeUi.setListener(gameUi[0]);
            }
            setContentView(root);
            try {
                android.view.WindowInsetsController c = getWindow().getInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(
                            android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } catch (Throwable ignored) {}
        }
    }
}
