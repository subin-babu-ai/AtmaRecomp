package com.ff6recomp;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

/**
 * A {@link Presentation} showing a {@link CompanionView} on a secondary display.
 *
 * The presentation uses a non-focusable window, which keeps audio routing and controller focus
 * with the game activity;
 * key events that reach it anyway are handed to the game's activity. It follows displays being
 * added or removed, and is taken down while the game is in the background.
 */
final class Companion implements DisplayManager.DisplayListener {
    private final Activity activity;
    private final CompanionView.SnapshotSource snapshots;
    private final CompanionView.Commands commands;
    private final DisplayManager displays;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final CompanionView.Session session = new CompanionView.Session();
    private Panel panel;
    private boolean started;
    private boolean keepOn = true;

    Companion(Activity activity, CompanionView.SnapshotSource snapshots, CompanionView.Commands commands) {
        this.activity = activity;
        this.snapshots = snapshots;
        this.commands = commands;
        this.displays = (DisplayManager) activity.getSystemService(Context.DISPLAY_SERVICE);
    }

    void start() {
        if (started) return;
        started = true;
        displays.registerDisplayListener(this, ui);
        update();
    }

    void stop() {
        if (!started) return;
        started = false;
        displays.unregisterDisplayListener(this);
        dismiss();
    }

    private Display gameDisplay() {
        if (Build.VERSION.SDK_INT >= 30) return activity.getDisplay();
        return activity.getWindowManager().getDefaultDisplay();
    }

    /** The first presentation display that is on and is not the game's own. */
    private Display pick() {
        Display game = gameDisplay();
        for (Display d : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (game != null && d.getDisplayId() == game.getDisplayId()) continue;
            if (d.getState() == Display.STATE_OFF) continue;
            return d;
        }
        return null;
    }

    private void update() {
        if (!started || activity.isFinishing()) return;
        Display d = pick();
        if (panel != null && (d == null || panel.getDisplay().getDisplayId() != d.getDisplayId())) dismiss();
        if (d != null && panel == null) {
            try {
                session.load(activity.getIntent().getStringExtra(GameActivity.EXTRA_GAME_DIR),
                        activity.getIntent().getStringExtra(GameActivity.EXTRA_MODS_PROFILE));
                Panel p = new Panel(activity, d);
                p.show();
                panel = p;
            } catch (WindowManager.InvalidDisplayException e) {
                panel = null;                       // the display went away meanwhile
            }
        }
    }

    /** GameActivity's idle rule: the panel holds the second screen on only while the game does. */
    void keepScreenOn(boolean on) {
        keepOn = on;
        Window w = panel == null ? null : panel.getWindow();
        if (w == null) return;
        if (on) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void dismiss() {
        if (panel == null) return;
        panel.view.stop();
        if (panel.web != null) panel.web.destroy();
        panel.dismiss();
        panel = null;
    }

    @Override public void onDisplayAdded(int id) { update(); }
    @Override public void onDisplayRemoved(int id) { update(); }
    @Override public void onDisplayChanged(int id) { update(); }

    /** The Guide tab's page; links elsewhere stay unopened so nothing leaves the second screen. */
    static final String GUIDE_URL = "https://ffvi-perfect-run.web.app/";

    private final class Panel extends Presentation {
        final CompanionView view;
        final FrameLayout root;
        WebView web;                                // made on the Guide tab's first showing, kept with its scroll

        Panel(Context outer, Display display) {
            super(outer, display);
            view = new CompanionView(getContext(), snapshots, session, commands);
            root = new FrameLayout(getContext());
            root.addView(view);
            // called from onDraw: lay out on the next frame, and only when the place changed
            view.guide = r -> view.post(() -> placeGuide(r));
        }

        private void placeGuide(android.graphics.RectF r) {
            if (r == null) {
                if (web != null) web.setVisibility(View.GONE);
                return;
            }
            if (web == null) {
                web = new WebView(getContext());
                web.getSettings().setJavaScriptEnabled(true);
                web.getSettings().setDomStorageEnabled(true);   // the guide keeps its checklist in localStorage
                web.setBackgroundColor(0);
                web.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        return !Uri.parse(GUIDE_URL).getHost().equals(req.getUrl().getHost());
                    }
                });
                web.loadUrl(GUIDE_URL);
                root.addView(web, new FrameLayout.LayoutParams(0, 0));
            }
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) web.getLayoutParams();
            int x = Math.round(r.left), y = Math.round(r.top), w = Math.round(r.width()), h = Math.round(r.height());
            if (lp.leftMargin != x || lp.topMargin != y || lp.width != w || lp.height != h) {
                lp.leftMargin = x;
                lp.topMargin = y;
                lp.width = w;
                lp.height = h;
                web.setLayoutParams(lp);
            }
            web.setVisibility(View.VISIBLE);
        }

        @Override
        protected void onCreate(Bundle state) {
            super.onCreate(state);
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | (keepOn ? WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON : 0));
            setContentView(root);
            hideBars(w);
            preferFastestMode(w);
            view.start();
        }

        @SuppressWarnings("deprecation")
        private void hideBars(Window w) {
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            }
        }

        /** The panel animates little, but scrolling and presses look better at the display's top rate. */
        private void preferFastestMode(Window w) {
            Display.Mode best = null;
            Display.Mode cur = getDisplay().getMode();
            for (Display.Mode m : getDisplay().getSupportedModes()) {
                if (m.getPhysicalWidth() != cur.getPhysicalWidth() || m.getPhysicalHeight() != cur.getPhysicalHeight()) continue;
                if (best == null || m.getRefreshRate() > best.getRefreshRate()) best = m;
            }
            if (best != null) {
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.preferredDisplayModeId = best.getModeId();
                w.setAttributes(lp);
            }
        }

        /** A touch here is someone playing too (GameActivity.onUserInteraction). */
        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && activity instanceof GameActivity) ((GameActivity) activity).companionTouched();
            return super.dispatchTouchEvent(e);
        }

        // The window is not focusable; anything that still arrives belongs to the game.
        @Override
        public boolean dispatchKeyEvent(KeyEvent e) {
            return activity.dispatchKeyEvent(e);
        }

        @Override
        public boolean dispatchGenericMotionEvent(MotionEvent e) {
            if (e.isFromSource(android.view.InputDevice.SOURCE_CLASS_JOYSTICK)) return activity.dispatchGenericMotionEvent(e);
            return super.dispatchGenericMotionEvent(e);
        }
    }
}
