package com.ff6recomp;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.TypefaceSpan;
import android.util.TypedValue;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;
import android.widget.TextView;

import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLSurface;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs the game in its own process (":game", AndroidManifest.xml). SDL2 owns the window, the
 * GLES context and input; its thread calls SDL_main in libff6game.so, which boots the lifted
 * FF6.exe (ff6_game_jni.c). The game draws OpenGL 1.x, which gl4es turns into GLES2.
 *
 * A black cover says "Starting…" over the surface (the boot log stays in game.log, not on screen)
 * until the native side logs "first frame presented", or "Loading your save…" with the save's
 * place and play time until the autoload logs that the chosen save is loaded (src/hle/ff6_sdl2.c).
 * The 2015 game can only enter a save through its title, so the autoload presses Continue or Load
 * Game for the player; behind the cover the game runs 8x faster with its sound off, the controller
 * is held back, and the cover fades out once the save is up. When the game stops (an
 * unimplemented import, a fault) the process ends and the launcher shows the last lines of the
 * log.
 *
 * Autosave (src/host/ff6_companion.c) writes its own slot to the Save States folder; a small
 * "Saved" notice shows in the corner after each one, and the same notice names the battle speed
 * when it changes (R3 or the companion). An autoload of "a" starts from that slot
 * through the title's Continue without replacing the player's quicksave.
 */
public final class GameActivity extends SDLActivity {
    static final String EXTRA_GAME_DIR = "game_dir";
    static final String EXTRA_STEAM_ACHIEVEMENTS = "steam_achievements_dir";
    static final String EXTRA_GAME_LIBRARY = "game_library";
    static final String EXTRA_MODS_PROFILE = "mods_profile";
    static final String EXTRA_COMPANION = "companion";
    static final String ASPECT_RATIO = "aspect_ratio";
    /** Pick a save at the title: "<which>:<play seconds>" (FF6_AUTOLOAD, src/hle/ff6_sdl2.c), "a"
     *  the autosave, then "|<place>" from the launcher for the cover, which the game never sees. */
    static final String EXTRA_AUTOLOAD = "autoload";
    /** The launcher's autosave setting (FF6_AUTOSAVE): on unless false. */
    static final String EXTRA_AUTOSAVE = "autosave";
    /** The launcher's random-battle rate (FF6_ENCOUNTERS): percent of the game's own, 100 by default. */
    static final String EXTRA_ENCOUNTERS = "encounters";
    /** The launcher's touch-controls setting: "1" always, "0" never, absent without a controller. */
    static final String EXTRA_TOUCH_CONTROLS = "touch_controls";
    private static final String FIRST_FRAME = "first frame presented";
    private static final int HIDE_GAME_KEYBOARD = 0x8000;  // src/hle/ff6_sdl2.c
    private static final int SDL_TEXTEDIT_HIDE = 3;        // SDLActivity.COMMAND_TEXTEDIT_HIDE
    /** The launcher's gold (Ff6Menu's titles), for the cover and the corner notice. */
    private static final int GOLD = 0xFFF2CF6E;
    private static final String[] AUTOLOAD_ENDED = {"autoload: the save is loaded", "autoload: no game after"};
    /** The cover goes this long after the first frame even if the autoload never says it ended. The
     *  autoload itself gives up 15 s after it (the title is left to the player then, with sound). */
    private static final long AUTOLOAD_COVER_MS = 20_000;
    /** The cover goes this long after the game starts whatever the log says (one it can't read). */
    private static final long COVER_MAX_MS = 60_000;
    /** With no input for this long the game stops holding the screens on, so the system's own
     *  timeout can turn them off (the game autosaves on its way to the background): a game left
     *  running, or one a build started with nobody there. Any input holds them again. */
    private static final long IDLE_SCREEN_MS = 3 * 60_000;
    /** IDLE_SCREEN_MS, or FF6_IDLE_SCREEN_S seconds (tests). */
    private long idleScreenMs = IDLE_SCREEN_MS;
    /** What the last input was, for the log when the screens are kept on longer. */
    private String lastInputKind = "start";
    private long lastInput = SystemClock.uptimeMillis();
    private boolean screenHeld = true;
    private final Runnable idleScreen = this::checkIdle;
    private boolean resumed, watchingScreenPower;
    private final BroadcastReceiver screenPower = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            updateBackgroundAudio();
        }
    };

    enum AspectRatio {
        ORIGINAL("Original (3:2)", 3, 2),
        WIDESCREEN("Widescreen (16:9)", 16, 9),
        FILL("Fill screen (stretch)", 0, 0);

        final String label;
        final int width, height;

        AspectRatio(String label, int width, int height) {
            this.label = label;
            this.width = width;
            this.height = height;
        }

        static AspectRatio read(String name) {
            for (AspectRatio ratio : values()) {
                if (ratio.name().equals(name)) return ratio;
            }
            return ORIGINAL;
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private View cover;
    private TextView notice, fps;
    private SteamAchievementPopup achievementPopup;
    private int autosavesSeen, speedSeen;
    /** coverUntilLoaded: an autoload runs behind the cover; holdPad: and the controller waits. */
    private boolean coverUntilLoaded, autoloadEnded, holdPad;
    private long coverShownAt, firstFrameAt;
    private File logFile;
    /** How much of game.log the cover's poll has read, and the end of that read (a marker can be
     *  split between two reads). */
    private long logRead;
    private String logCarry = "";
    private TouchControls controls;
    private Companion companion;
    /** The launcher's Controller buttons (PadMap): a physical controller's buttons as the game sees them. */
    private PadMap padMap = new PadMap();
    private final SparseArray<KeyEvent> heldGameButtons = new SparseArray<>();
    private AlertDialog controllerDialog;
    private static native void nativeTouchButtons(int buttons);
    private static native byte[] nativeCompanionState();
    private static native int nativeCompanionSet(int what, int value);
    private static native int nativeCompanionLoad(byte[] slot);
    private static native boolean nativeCompanionCancelLoad(int request);
    private static native int nativeAutosaves();
    private static native int nativeBattleSpeed();
    private static native int nativeEncounterRate();
    /** Frames shown per second, in tenths (0 before the first measurement). */
    private static native int nativeFrameRate();
    /** The in-game settings (GameMenu): the game waits while they are open. */
    private static native void nativePause(boolean on);
    private static native void nativeAudioBackground(boolean on);
    private static native void nativeSetVolume(int percent);
    private static native void nativeSetAutosave(int minutes);
    /** Leave game: an autosave now if the player could save (nativeLeaveState: 0 waiting, 1 saved, 2 failed). */
    private static native void nativeLeaveSave();
    private static native int nativeLeaveState();
    private static native void nativeCancelLeaveSave();
    /** The player could save now: not in a battle, a scene or a menu (as of the last frame). */
    private static native boolean nativeCanSave();
    private static final int PANEL_SPEED = 1, PANEL_ENCOUNTERS = 2;
    private static final int PANEL_SAVE = 3, PANEL_BATTLE = 4;
    /** The touch controller's bit for Y (TouchControls, src/hle/ff6_sdl2.c): FF6's menu button. */
    private static final int TOUCH_Y = 1 << 7;

    /** What the companion's buttons do. */
    private final class PanelCommands implements CompanionView.Commands {
        /** FF6 opens its menu with Y: pressed as the player's own controller when there is one,
         *  otherwise through the touch controller. */
        @Override public void menu() {
            int pad = gamepadId();
            if (pad >= 0) {
                long now = android.os.SystemClock.uptimeMillis();
                int y = padMap.physicalFor(android.view.KeyEvent.KEYCODE_BUTTON_Y);   // the Menu button, as remapped
                dispatchKeyEvent(new android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN,
                        y, 0, 0, pad, 0, 0, android.view.InputDevice.SOURCE_GAMEPAD));
                ui.postDelayed(() -> dispatchKeyEvent(new android.view.KeyEvent(now, android.os.SystemClock.uptimeMillis(),
                        android.view.KeyEvent.ACTION_UP, y, 0, 0, pad, 0, 0,
                        android.view.InputDevice.SOURCE_GAMEPAD)), 120);
            } else {
                nativeTouchButtons(TOUCH_Y);
                ui.postDelayed(() -> { if (controls != null) controls.releaseAll(); }, 120);
            }
        }

        /** The game saves itself into its Continue slot (src/host/ff6_companion.c); once its file is
         *  written, that slot is kept as a save state (SaveStates). */
        @Override public void save(java.util.function.Consumer<String> note) {
            String game = getIntent().getStringExtra(EXTRA_GAME_DIR);
            if (saving || loading || game == null) return;
            saving = true;
            int request = nativeCompanionSet(PANEL_SAVE, 0);
            note.accept("Saving…");
            new Thread(() -> {
                String message = waitForSave(game, request);
                ui.post(() -> {
                    saving = false;
                    if (!isFinishing()) note.accept(message);
                });
            }, "FF6 save state").start();
        }

        /** Restore the newest kept state on the running game's field thread. */
        @Override public void load(java.util.function.Consumer<String> note) {
            if (loading) return;
            if (saving) {
                note.accept("Wait for the save to finish");
                return;
            }
            if ("battle".equals(companionStatus().optString("mode"))) {
                note.accept("Finish the battle before loading");
                return;
            }
            java.util.List<SaveStates.Save> kept = SaveStates.kept(GameActivity.this);
            if (kept.isEmpty()) {
                note.accept("No save states yet: Save keeps one");
                return;
            }
            SaveStates.Save save = kept.get(0);
            if (controls != null) controls.releaseAll();
            int request = nativeCompanionLoad(save.data);
            if (request == 0) {
                note.accept("Could not read the quicksave");
                return;
            }
            loading = true;
            note.accept("Loading…");
            new Thread(() -> {
                String message = waitForLoad(request, save);
                ui.post(() -> {
                    loading = false;
                    if (!isFinishing()) note.accept(message);
                });
            }, "FF6 load state").start();
        }

        @Override public int battle(int op, int arg) {
            return nativeCompanionSet(PANEL_BATTLE, op << 16 | (arg & 0xFFFF));
        }

        @Override public void set(int what, int value) {
            nativeCompanionSet(what, value);
        }
    }

    private boolean saving, loading;

    private String waitForSave(String game, int request) {
        long revision = -1;
        for (int i = 0; i < 100; i++) {
            SystemClock.sleep(100);
            if (revision < 0) {
                JSONObject state = companionStatus();
                if (state.optInt("saveRequest") != request) continue;
                switch (state.optString("saveError")) {
                    case "battle": return "Can't save during a battle";
                    case "no game": return "Enter the game before saving";
                    case "busy": return "Can't save right now: wait until you can move";
                    case "write failed": return "Could not write the quicksave. Try again.";
                    default: revision = state.optLong("saveRevision", -1);
                }
            }
            try {
                SaveStates.Save save = SaveStates.keepContinue(this, game, revision);
                if (save != null) return "Saved  ·  " + save.time();
            } catch (IOException e) {
                return "Could not keep the quicksave: " + e.getMessage();
            }
        }
        return "The game did not finish saving. Try again.";
    }

    /** The game takes the request on the field within 3 s or it is withdrawn; once taken, the
     *  reload normally ends in a second or two. After 30 s the buttons are given back (the note
     *  says so) rather than staying busy for the rest of the session. */
    private String waitForLoad(int request, SaveStates.Save save) {
        long start = SystemClock.uptimeMillis(), deadline = start + 3000, giveUp = start + 30_000;
        boolean waitingForField = true;
        while (SystemClock.uptimeMillis() < giveUp) {
            SystemClock.sleep(100);
            JSONObject state = companionStatus();
            if (state.optInt("loadRequest") == request) {
                return state.optString("loadError").isEmpty()
                        ? "Loaded  ·  " + save.time() : "Could not restore the quicksave";
            }
            if (waitingForField && SystemClock.uptimeMillis() >= deadline) {
                if (nativeCompanionCancelLoad(request)) return "Return to the field to load a quicksave";
                waitingForField = false;
            }
        }
        return "The game has not finished loading";
    }

    private static JSONObject companionStatus() {
        try {
            return new JSONObject(new String(nativeCompanionState(), StandardCharsets.UTF_8));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private static int gamepadId() {
        for (int id : android.view.InputDevice.getDeviceIds()) {
            android.view.InputDevice d = android.view.InputDevice.getDevice(id);
            if (d != null && !d.isVirtual() && d.supportsSource(android.view.InputDevice.SOURCE_GAMEPAD)) return id;
        }
        return -1;
    }

    static File logFile(android.app.Activity a) {
        File dir = new File(a.getExternalFilesDir(null), "logs");
        dir.mkdirs();
        return new File(dir, "game.log");
    }

    @Override
    protected String[] getLibraries() {
        return new String[] { "SDL2" };
    }

    @Override
    public void loadLibraries() {
        super.loadLibraries();
        System.load(getMainSharedObject());
    }

    @Override
    protected String getMainSharedObject() {
        String path = getIntent().getStringExtra(EXTRA_GAME_LIBRARY);
        return path != null ? path : new File(getApplicationInfo().nativeLibraryDir, "libff6game.so").getPath();
    }

    @Override
    protected SDLSurface createSDLSurface(Context context) {
        return new GameSurface(context, AspectRatio.read(getIntent().getStringExtra(ASPECT_RATIO)),
                getIntent().getIntExtra(GameSettings.RESOLUTION.key, 100) / 100f);
    }

    @Override
    protected boolean onUnhandledMessage(int command, Object param) {
        if (command != HIDE_GAME_KEYBOARD) return super.onUnhandledMessage(command, param);
        if (mScreenKeyboardShown) SDLActivity.sendMessage(SDL_TEXTEDIT_HIDE, 0);
        return true;
    }

    @Override
    protected String[] getArguments() {                 // SDL_main's argv[1..3]
        String gameDir = getIntent().getStringExtra(EXTRA_GAME_DIR);
        String profile = getIntent().getStringExtra(EXTRA_MODS_PROFILE);
        return new String[] { gameDir == null ? "" : gameDir, logFile(this).getAbsolutePath(),
                              profile == null ? "" : profile };
    }

    /** Developer switches for the game process (the FF6_* environment variables the native code
     *  reads, e.g. FF6_LOG_OBB=1): KEY=VALUE lines in files/env.txt, if that file exists. */
    private void loadDevEnv() {
        File f = new File(getExternalFilesDir(null), "env.txt");
        if (!f.isFile()) return;
        try {
            for (String line : java.nio.file.Files.readAllLines(f.toPath())) {
                line = line.trim();
                int eq = line.indexOf('=');
                if (line.startsWith("#") || eq <= 0) continue;
                android.system.Os.setenv(line.substring(0, eq).trim(), line.substring(eq + 1).trim(), true);
            }
        } catch (Exception ignored) {
            // no switches
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        loadDevEnv();
        padMap = PadMap.parse(getIntent().getStringExtra(PadMap.EXTRA));
        AspectRatio aspect = AspectRatio.read(getIntent().getStringExtra(ASPECT_RATIO));
        try {
            android.system.Os.setenv("FF6_WIDESCREEN", aspect == AspectRatio.WIDESCREEN ? "1" : "0", true);
        } catch (android.system.ErrnoException ignored) {
            // Use the original camera projection if the setting cannot be passed to the game.
        }
        String autoload = getIntent().getStringExtra(EXTRA_AUTOLOAD), place = "";
        int bar = autoload == null ? -1 : autoload.indexOf('|');
        if (bar >= 0) {
            place = autoload.substring(bar + 1);
            autoload = autoload.substring(0, bar);
        }
        String steamAchievements = getIntent().getStringExtra(EXTRA_STEAM_ACHIEVEMENTS);
        try {
            android.system.Os.setenv("FF6_STATES_DIR", SaveStates.dir(this).getAbsolutePath(), true);
            if (steamAchievements != null) android.system.Os.setenv("FF6_STEAM_ACHIEVEMENTS_DIR", steamAchievements, true);
            // minutes between autosaves (0 off); older launchers sent a switch
            if (android.system.Os.getenv("FF6_AUTOSAVE") == null)
                android.system.Os.setenv("FF6_AUTOSAVE", String.valueOf(getIntent().getIntExtra(GameSettings.AUTOSAVE.key,
                        getIntent().getBooleanExtra(EXTRA_AUTOSAVE, true) ? 1 : 0)), true);
            if (android.system.Os.getenv("FF6_BATTLE_SPEED") == null)
                android.system.Os.setenv("FF6_BATTLE_SPEED", String.valueOf(getIntent().getIntExtra(GameSettings.BATTLE_SPEED.key, 1)), true);
            if (android.system.Os.getenv("FF6_EXP") == null)
                android.system.Os.setenv("FF6_EXP", String.valueOf(getIntent().getIntExtra(GameSettings.EXP.key, 1)), true);
            if (android.system.Os.getenv("FF6_VOLUME") == null)
                android.system.Os.setenv("FF6_VOLUME", String.valueOf(getIntent().getIntExtra(GameSettings.VOLUME.key, 100)), true);
            if (android.system.Os.getenv("FF6_ENCOUNTERS") == null)
                android.system.Os.setenv("FF6_ENCOUNTERS", String.valueOf(getIntent().getIntExtra(EXTRA_ENCOUNTERS, 100)), true);
            if (autoload != null && autoload.startsWith("a")) {
                // the autosave, read by the title's Continue in place of the player's quicksave
                android.system.Os.setenv("FF6_CONTINUE_FILE", SaveStates.autosaveFile(this).getAbsolutePath(), true);
                autoload = "c" + autoload.substring(1);
            }
            if (autoload != null) android.system.Os.setenv("FF6_AUTOLOAD", autoload, true);
        } catch (android.system.ErrnoException ignored) {
            // the title waits for the player instead, and autosave stays off
        }
        logFile = logFile(this);
        logFile.delete();                               // the poll must not show the last run's log
        super.onCreate(state);
        if (mBrokenLibraries || mLayout == null) return;
        mLayout.setBackgroundColor(Color.BLACK);
        RelativeLayout.LayoutParams surfacePosition = new RelativeLayout.LayoutParams(-1, -1);
        surfacePosition.addRule(RelativeLayout.CENTER_IN_PARENT);
        mSurface.setLayoutParams(surfacePosition);
        setWindowStyle(true);
        // a game: the screen stays on while someone plays (holdScreen), until the launcher's
        // Screens turn off setting (never: a year)
        int idleMinutes = getIntent().getIntExtra(GameSettings.SCREEN_OFF.key, (int) (IDLE_SCREEN_MS / 60_000));
        idleScreenMs = idleMinutes > 0 ? idleMinutes * 60_000L : 365L * 24 * 3_600_000L;
        String idle = android.system.Os.getenv("FF6_IDLE_SCREEN_S");
        if (idle != null) {
            try {
                idleScreenMs = Math.max(5, Long.parseLong(idle.trim())) * 1000;
            } catch (NumberFormatException ignored) {
                // keep the default
            }
        }
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String touch = android.system.Os.getenv("FF6_TOUCH_CONTROLS");
        if (touch != null) settings.put(TOUCH_KEY, touchMode(touch));
        controls = new TouchControls(this, GameActivity::nativeTouchButtons,
                touch != null ? touch : getIntent().getStringExtra(EXTRA_TOUCH_CONTROLS),
                aspect == AspectRatio.FILL ? 0 : aspect.width / (float) aspect.height,
                getIntent().getIntExtra(GameSettings.TOUCH_SIZE.key, 100) / 100f,
                getIntent().getIntExtra(GameSettings.TOUCH_OPACITY.key, 100) / 100f,
                getIntent().getBooleanExtra(GameSettings.TOUCH_HAPTICS, true));
        mLayout.addView(controls, new ViewGroup.LayoutParams(-1, -1));

        // FF6_COMPANION can override which state the second screen starts in.
        String c = android.system.Os.getenv("FF6_COMPANION");
        if (c != null) settings.put(EXTRA_COMPANION, "0".equals(c) ? 0 : 1);
        companion = new Companion(this, GameActivity::nativeCompanionState, new PanelCommands());

        coverUntilLoaded = holdPad = autoload != null && !autoload.isEmpty();
        cover = coverView(coverUntilLoaded ? "Loading your save…" : "Starting…",
                coverUntilLoaded ? saveLabel(place, autoload) : "");
        mLayout.addView(cover, new ViewGroup.LayoutParams(-1, -1));
        coverShownAt = SystemClock.uptimeMillis();

        float density = getResources().getDisplayMetrics().density;
        notice = new TextView(this);
        notice.setTextColor(GOLD);
        notice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        notice.setTypeface(android.graphics.Typeface.create("serif", android.graphics.Typeface.BOLD));
        notice.setCompoundDrawablePadding(Math.round(6 * density));
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
        pill.setColor(0xC0101830);
        pill.setStroke(Math.max(1, Math.round(density)), 0x80F2CF6E);
        pill.setCornerRadius(14 * density);
        notice.setBackground(pill);
        notice.setPadding(Math.round(14 * density), Math.round(5 * density), Math.round(14 * density), Math.round(5 * density));
        notice.setAlpha(0);
        boolean showFps = getIntent().getBooleanExtra(GameSettings.SHOW_FPS, false);
        RelativeLayout.LayoutParams np = new RelativeLayout.LayoutParams(-2, -2);
        np.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        np.addRule(RelativeLayout.ALIGN_PARENT_END);
        np.topMargin = np.rightMargin = Math.round(16 * density);
        if (showFps) np.topMargin += Math.round(26 * density);      // under the counter
        mLayout.addView(notice, np);
        {
            // the frame rate counter: the frames the screen shows each second (src/hle/ff6_sdl2.c)
            fps = new TextView(this);
            fps.setTextColor(0xFFE8ECF8);
            fps.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            fps.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
            android.graphics.drawable.GradientDrawable chip = new android.graphics.drawable.GradientDrawable();
            chip.setColor(0x99000000);
            chip.setCornerRadius(8 * density);
            fps.setBackground(chip);
            fps.setPadding(Math.round(8 * density), Math.round(2 * density), Math.round(8 * density), Math.round(2 * density));
            fps.setVisibility(View.GONE);
            RelativeLayout.LayoutParams fp = new RelativeLayout.LayoutParams(-2, -2);
            fp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            fp.addRule(RelativeLayout.ALIGN_PARENT_END);
            fp.topMargin = fp.rightMargin = Math.round(8 * density);
            mLayout.addView(fps, fp);
        }
        if (steamAchievements != null && mLayout instanceof RelativeLayout gameLayout) {
            achievementPopup = new SteamAchievementPopup(this, gameLayout, new File(steamAchievements));
        }
        // the game keeps the focus with a controller in use (outside touch mode): Android would
        // draw its default focus highlight, a light veil, over the whole picture
        if (mSurface != null && Build.VERSION.SDK_INT >= 26) mSurface.setDefaultFocusHighlightEnabled(false);
        if (Build.VERSION.SDK_INT >= 33) {
            // ignored where Back still comes as KEYCODE_BACK (not opted in): dispatchKeyEvent has it
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> toggleMenu(false));
        }
        ui.post(this::poll);
    }

    /** The cover: black, a title in the launcher's gold serif, the save under it, a small spinner.
     *  It takes the touches meant for the game while it is up. */
    private View coverView(String title, String detail) {
        float density = getResources().getDisplayMetrics().density;
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER);
        box.setBackgroundColor(Color.BLACK);
        box.setClickable(true);
        TextView head = new TextView(this);
        head.setText(title);
        head.setTextColor(GOLD);
        head.setTypeface(Ff6Menu.SERIF);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        box.addView(head, new android.widget.LinearLayout.LayoutParams(-2, -2));     // centred, not full width
        if (!detail.isEmpty()) {
            TextView line = new TextView(this);
            line.setText(detail);
            line.setTextColor(MainActivity.DIM);
            line.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(-2, -2);
            lp.topMargin = Math.round(6 * density);
            box.addView(line, lp);
        }
        android.widget.ProgressBar spin = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        spin.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(GOLD));
        android.widget.LinearLayout.LayoutParams sp = new android.widget.LinearLayout.LayoutParams(
                Math.round(22 * density), Math.round(22 * density));
        sp.topMargin = Math.round(20 * density);
        box.addView(spin, sp);
        return box;
    }

    /** "Narshe Mines  ·  0:41:05": the launcher's place and the autoload's play time. */
    static String saveLabel(String place, String autoload) {
        String time = "";
        int colon = autoload.indexOf(':');
        if (colon >= 0) {
            try {
                long s = Long.parseLong(autoload.substring(colon + 1).trim());
                time = String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
            } catch (NumberFormatException ignored) {
                // no time then
            }
        }
        if (place.isEmpty()) return time;
        return time.isEmpty() ? place : place + "  ·  " + time;
    }

    /** The corner notice: "Saved" after each autosave (none for the save made when the game leaves
     *  the screen), and the battle speed when it changes. */
    private void watchNotices() {
        int count = nativeAutosaves();
        if (count != autosavesSeen) {
            autosavesSeen = count;
            showNotice("Saved");
        }
        int speed = nativeBattleSpeed();
        if ((speed & 0xFF) != speedSeen) {
            speedSeen = speed & 0xFF;
            // short enough to stay clear of the field's hint window (top left) in widescreen
            showNotice("Battle speed " + speedSeen + "×" + ((speed & 0x100) != 0 ? " · Auto: 4×" : ""));
        }
        ui.postDelayed(this::watchNotices, 250);
    }

    /** The counter, twice a second while it is on. */
    private void showFrameRate() {
        ui.removeCallbacks(frameRate);
        if (!fpsOn()) return;
        int tenths = nativeFrameRate();
        fps.setText(tenths > 0 ? Math.round(tenths / 10f) + " FPS" : "– FPS");
        ui.postDelayed(frameRate, 500);
    }

    private final Runnable frameRate = this::showFrameRate;

    private boolean fpsOn() {
        return setting(GameSettings.SHOW_FPS) != 0;
    }

    private void showNotice(String text) {
        showNotice(text, 1600);
    }

    private void showNotice(String text, long hold) {
        notice.setText(text);
        notice.animate().cancel();
        notice.animate().alpha(1).setStartDelay(0).setDuration(200).withEndAction(() ->
                notice.animate().alpha(0).setStartDelay(hold).setDuration(400)).start();
    }

    // ---- the in-game settings ------------------------------------------------------------------

    private GameMenu menu;
    private boolean started, leaving;
    /** The in-game settings' values (GameSettings' keys), from the launcher's at the start. */
    private final Map<String, Integer> settings = new HashMap<>();
    /** The changes go to the launcher in order, off the UI thread (GameSettings.keepFromGame). */
    private final ExecutorService keeper = Executors.newSingleThreadExecutor();
    /** The stick or D-pad hat in the menu: the direction held, repeated while held. */
    private int stickDirection;
    private final Runnable stickRepeat = new Runnable() {
        @Override public void run() {
            if (stickDirection == 0 || menu == null || !menu.isOpen()) return;
            menu.move(stickDirection);
            ui.postDelayed(this, 110);
        }
    };
    private static final String TOUCH_KEY = EXTRA_TOUCH_CONTROLS;
    private static final String[] TOUCH_MODES = {"0", "auto", "1"};

    private static int touchMode(String mode) {
        return "0".equals(mode) ? 0 : "1".equals(mode) ? 2 : 1;
    }

    /** A setting as it is now: battle speed and random battles as the game has them (R3 and the
     *  second screen change those), the rest as the launcher sent them or the menu set them. */
    private int setting(String key) {
        if (key.equals(GameSettings.BATTLE_SPEED.key)) return Math.max(1, nativeBattleSpeed() & 0xFF);
        if (key.equals(EXTRA_ENCOUNTERS)) return nativeEncounterRate();
        Integer v = settings.get(key);
        return v != null ? v : settingAtStart(key);
    }

    private int settingAtStart(String key) {
        android.content.Intent i = getIntent();
        if (key.equals(GameSettings.SHOW_FPS)) return i.getBooleanExtra(key, false) ? 1 : 0;
        if (key.equals(GameSettings.TOUCH_HAPTICS)) return i.getBooleanExtra(key, true) ? 1 : 0;
        if (key.equals(EXTRA_COMPANION)) return i.getBooleanExtra(key, true) ? 1 : 0;
        if (key.equals(TOUCH_KEY)) return touchMode(i.getStringExtra(TOUCH_KEY));
        if (key.equals(EXTRA_ENCOUNTERS)) return i.getIntExtra(key, 100);
        if (key.equals(GameSettings.AUTOSAVE.key))
            return i.getIntExtra(key, i.getBooleanExtra(EXTRA_AUTOSAVE, true) ? 1 : 0);
        if (key.equals(GameSettings.SCREEN_OFF.key)) return i.getIntExtra(key, (int) (IDLE_SCREEN_MS / 60_000));
        for (GameSettings.Choice c : new GameSettings.Choice[] {GameSettings.VOLUME, GameSettings.TOUCH_SIZE,
                GameSettings.TOUCH_OPACITY, GameSettings.BATTLE_SPEED}) {
            if (c.key.equals(key)) return i.getIntExtra(key, c.fallback);
        }
        return 0;
    }

    /** A change from the menu: applied now, and kept for the launcher. */
    private void changeSetting(String key, int value) {
        settings.put(key, value);
        String kept = String.valueOf(value);
        if (key.equals(GameSettings.BATTLE_SPEED.key)) {
            nativeCompanionSet(PANEL_SPEED, value);
        } else if (key.equals(EXTRA_ENCOUNTERS)) {
            nativeCompanionSet(PANEL_ENCOUNTERS, value);
        } else if (key.equals(GameSettings.AUTOSAVE.key)) {
            nativeSetAutosave(value);
        } else if (key.equals(GameSettings.VOLUME.key)) {
            nativeSetVolume(value);
        } else if (key.equals(EXTRA_COMPANION)) {
            if (value != 0 && resumed) {
                companion.keepScreenOn(screenHeld);
                companion.start();
            } else {
                companion.stop();
            }
        } else if (key.equals(GameSettings.SHOW_FPS)) {
            placeNotice();
            if (value != 0 && started) {
                fps.setVisibility(View.VISIBLE);
                showFrameRate();
            } else {
                fps.setVisibility(View.GONE);
            }
        } else if (key.equals(GameSettings.SCREEN_OFF.key)) {
            idleScreenMs = value > 0 ? value * 60_000L : 365L * 24 * 3_600_000L;
            ui.removeCallbacks(idleScreen);
            ui.postDelayed(idleScreen, idleScreenMs);
        } else if (key.equals(TOUCH_KEY) || key.startsWith("touch_")) {
            if (key.equals(TOUCH_KEY)) kept = TOUCH_MODES[Math.max(0, Math.min(2, value))];
            if (controls != null) {
                controls.setStyle(TOUCH_MODES[Math.max(0, Math.min(2, setting(TOUCH_KEY)))],
                        setting(GameSettings.TOUCH_SIZE.key) / 100f, setting(GameSettings.TOUCH_OPACITY.key) / 100f,
                        setting(GameSettings.TOUCH_HAPTICS) != 0);
            }
        }
        keepSetting(key, kept);
    }

    private void keepSetting(String key, String value) {
        keeper.execute(() -> GameSettings.keepFromGame(getApplicationContext(), key, value));
    }

    private AlertDialog showControllerDialog(AlertDialog.Builder builder) {
        if (!menuOpen() || isFinishing() || isDestroyed()) return null;
        if (controllerDialog != null) controllerDialog.dismiss();
        controllerDialog = Ff6Menu.show(builder);
        return controllerDialog;
    }

    private void openControllerButtons() {
        String[] choices = new String[PadMap.FUNCTIONS.length + 1];
        for (int i = 0; i < PadMap.FUNCTIONS.length; i++)
            choices[i] = PadMap.FUNCTIONS[i] + "   ·   " + PadMap.name(padMap.button(i));
        choices[choices.length - 1] = "Standard layout";
        PadMap.controllerListKeys(showControllerDialog(Ff6Menu.dialog(this)
                .setTitle("Controller buttons")
                .setItems(choices, (dialog, which) -> {
                    if (which == PadMap.FUNCTIONS.length) {
                        padMap = new PadMap();
                        keepControllerLayout();
                    } else {
                        padMap.capture(this, which, button -> {
                            padMap.assign(which, button);
                            keepControllerLayout();
                        }, this::showControllerDialog);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)));
    }

    private void keepControllerLayout() {
        keepSetting(PadMap.PREF, padMap.toString());
        menu.refreshControllerLayout();
    }

    /** The corner notice sits under the frame rate counter while it shows. */
    private void placeNotice() {
        RelativeLayout.LayoutParams np = (RelativeLayout.LayoutParams) notice.getLayoutParams();
        float density = getResources().getDisplayMetrics().density;
        np.topMargin = Math.round((fpsOn() ? 42 : 16) * density);
        notice.setLayoutParams(np);
    }

    private GameMenu menu() {
        if (menu != null) return menu;
        List<GameMenu.Item> items = new ArrayList<>();
        items.add(GameMenu.Item.of(GameSettings.BATTLE_SPEED, "Battle speed"));
        items.add(new GameMenu.Item(EXTRA_ENCOUNTERS, "Random battles", new int[] {0, 50, 100, 200},
                new String[] {"None", "Half", "Normal", "Double"}));
        items.add(new GameMenu.Item(GameSettings.AUTOSAVE.key, "Autosave", GameSettings.AUTOSAVE.values,
                new String[] {"Every minute", "Every 5 min", "Every 10 min", "Off"}));
        items.add(GameMenu.Item.of(GameSettings.VOLUME, "Game volume"));
        items.add(GameMenu.Item.toggle(GameSettings.SHOW_FPS, "Frame rate counter"));
        items.add(new GameMenu.Item(GameSettings.SCREEN_OFF.key, "Screens turn off", GameSettings.SCREEN_OFF.values,
                new String[] {"After 3 min", "After 10 min", "After 30 min", "Never"}));
        items.add(new GameMenu.Item(TOUCH_KEY, "Touch controls", new int[] {0, 1, 2},
                new String[] {"Never", "No controller", "Always"}));
        items.add(GameMenu.Item.of(GameSettings.TOUCH_SIZE, "Touch control size"));
        items.add(GameMenu.Item.of(GameSettings.TOUCH_OPACITY, "Touch control opacity"));
        items.add(GameMenu.Item.toggle(GameSettings.TOUCH_HAPTICS, "Touch vibration"));
        items.add(GameMenu.Item.toggle(EXTRA_COMPANION, "Companion screen"));
        menu = new GameMenu(this, new GameMenu.Host() {
            @Override public int value(String key) {
                return setting(key);
            }

            @Override public void set(String key, int value) {
                changeSetting(key, value);
            }

            @Override public void controllerButtons() {
                openControllerButtons();
            }

            @Override public String controllerLayout() {
                return padMap.label();
            }

            @Override public void resume() {
                closeMenu(true);
            }

            @Override public void leave(boolean withoutSaving) {
                leaveGame(withoutSaving);
            }

            @Override public String leaveNote() {
                if (setting(GameSettings.AUTOSAVE.key) <= 0) return "Autosave is off: anything since your last save is lost.";
                if (nativeCanSave()) return "Your progress is autosaved first.";
                return "The game can't save " + ("battle".equals(companionStatus().optString("mode"))
                        ? "during a battle" : "right now") + ": anything since your last save is lost.";
            }
        }, items, gamepadId() >= 0);
        mLayout.addView(menu, new ViewGroup.LayoutParams(-1, -1));
        return menu;
    }

    private boolean menuOpen() {
        return menu != null && menu.isOpen();
    }

    /** Over the game, which waits: not before it shows (the cover) or while it is leaving. */
    private void openMenu(boolean controller) {
        if (!started || leaving || menuOpen() || isFinishing() || mLayout == null) return;
        releaseGameButtons();
        if (controls != null) controls.releaseAll();
        dropMenuTab();
        nativePause(true);
        menu().show(controller);
        getSharedPreferences("ff6game", MODE_PRIVATE).edit().putBoolean("menu_used", true).apply();
    }

    private void closeMenu(boolean animate) {
        if (!menuOpen()) return;
        if (controllerDialog != null) {
            controllerDialog.dismiss();
            controllerDialog = null;
        }
        menu.hide(animate);
        stickDirection = 0;
        ui.removeCallbacks(stickRepeat);
        nativePause(false);
        if (mSurface != null) mSurface.requestFocus();          // the game's keys go to SDL again
    }

    private void toggleMenu(boolean controller) {
        if (menuOpen()) {
            if (!menu.back()) closeMenu(true);
        } else {
            openMenu(controller);
        }
    }

    private TextView menuTab;

    /** Until the player has opened it once: a tab at the right edge, where the swipe starts, that
     *  says how to open the settings (and opens them when tapped). */
    private void menuHint() {
        if (isFinishing() || leaving || menuOpen() || menuTab != null
                || getSharedPreferences("ff6game", MODE_PRIVATE).getBoolean("menu_used", false)) return;
        float density = getResources().getDisplayMetrics().density;
        SpannableStringBuilder text = new SpannableStringBuilder("‹  Settings");
        text.setSpan(new TypefaceSpan("serif"), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int from = text.length();
        text.append("\nSwipe in from the edge");
        if (gamepadId() >= 0) {
            text.append("\nor press ").append(PadMap.name(padMap.physicalFor(android.view.KeyEvent.KEYCODE_BUTTON_THUMBL)));
        }
        text.setSpan(new AbsoluteSizeSpan(12, true), from, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(0xFFA9B6DC), from, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView tab = new TextView(this);
        tab.setText(text);
        tab.setTextColor(GOLD);
        tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tab.setGravity(Gravity.END);
        tab.setLineSpacing(2 * density, 1);
        float r = 14 * density;
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(0xE6101830);
        shape.setStroke(Math.max(1, Math.round(density)), 0x80F2CF6E);
        shape.setCornerRadii(new float[] {r, r, 0, 0, 0, 0, r, r});
        tab.setBackground(shape);
        tab.setPadding(Math.round(16 * density), Math.round(10 * density), Math.round(16 * density), Math.round(10 * density));
        tab.setOnClickListener(v -> openMenu(false));
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(-2, -2);
        lp.addRule(RelativeLayout.ALIGN_PARENT_END);
        lp.addRule(RelativeLayout.CENTER_VERTICAL);
        lp.rightMargin = -Math.round(2 * density);                 // the edge's own stroke off screen
        tab.setAlpha(0);
        mLayout.addView(tab, lp);
        menuTab = tab;
        float nudge = -10 * density;
        tab.post(() -> {
            tab.setTranslationX(tab.getWidth());
            tab.animate().alpha(1).translationX(0).setDuration(320).setInterpolator(new android.view.animation.DecelerateInterpolator(2f))
                    .withEndAction(() -> tab.animate().translationX(nudge).setStartDelay(500).setDuration(220)
                            .withEndAction(() -> tab.animate().translationX(0).setStartDelay(0).setDuration(260)
                                    .withEndAction(() -> tab.animate().alpha(0).translationX(tab.getWidth()).setStartDelay(6000)
                                            .setDuration(320).withEndAction(this::dropMenuTab).start())
                                    .start())
                            .start())
                    .start();
        });
    }

    private void dropMenuTab() {
        if (menuTab == null) return;
        menuTab.animate().cancel();
        mLayout.removeView(menuTab);
        menuTab = null;
    }

    // ---- the side swipe --------------------------------------------------------------------------

    /** A swipe in from the left or right edge opens the settings (and closes them), like Back.
     *  Gesture navigation's own Back swipe takes two swipes while the game hides the system bars
     *  (the first only shows them), so the game sees the swipe itself; once the bars show, the
     *  system's Back swipe takes over (the touch is cancelled here) and arrives as Back. */
    private static final float EDGE_DP = 24, SWIPE_DP = 40;
    private int edgePointer = -1, edgeInward;
    private float edgeX, edgeY;
    /** The rest of a side swipe after it opened the menu: no one else's. */
    private boolean edgeSwallow;

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        lastInputKind = "touch";
        int action = e.getActionMasked();
        if (edgeSwallow) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) edgeSwallow = false;
            return true;
        }
        if (sideSwipe(e)) {
            edgeSwallow = action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL;
            MotionEvent cancel = MotionEvent.obtain(e);              // the game and the touch controls let go
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
            getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            toggleMenu(false);
            return true;
        }
        return super.dispatchTouchEvent(e);
    }

    /** True once a finger that came down at a side edge has gone far enough inward, and more
     *  across than up or down. */
    private boolean sideSwipe(MotionEvent e) {
        int action = e.getActionMasked();
        float density = getResources().getDisplayMetrics().density;
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (action == MotionEvent.ACTION_DOWN) edgePointer = -1;
            if (edgePointer >= 0 || !started || leaving) return false;
            int i = e.getActionIndex();
            float x = e.getX(i), width = getWindow().getDecorView().getWidth(), zone = EDGE_DP * density;
            edgeInward = x <= zone ? 1 : x >= width - zone ? -1 : 0;
            if (edgeInward != 0) {
                edgePointer = e.getPointerId(i);
                edgeX = x;
                edgeY = e.getY(i);
            }
            return false;
        }
        if (edgePointer < 0) return false;
        int i = e.findPointerIndex(edgePointer);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || i < 0
                || (action == MotionEvent.ACTION_POINTER_UP && e.getActionIndex() == i)) {
            edgePointer = -1;
            return false;
        }
        if (action != MotionEvent.ACTION_MOVE) return false;
        float in = (e.getX(i) - edgeX) * edgeInward, across = Math.abs(e.getY(i) - edgeY);
        if (across > SWIPE_DP * density || in < -8 * density) {
            edgePointer = -1;                                        // a drag along the edge, not a swipe in
            return false;
        }
        if (in >= SWIPE_DP * density && in > 1.5f * across) {
            edgePointer = -1;
            return true;
        }
        return false;
    }

    private String leaveFailure;

    /** Leave after a completed autosave or after the player confirms leaving without a new one. */
    private void leaveGame(boolean withoutSaving) {
        if (leaving) return;
        boolean save = !withoutSaving && setting(GameSettings.AUTOSAVE.key) > 0 && nativeCanSave();
        leaving = true;
        if (save) nativeLeaveSave();
        closeMenu(false);
        View bye = coverView("Leaving…", save ? "Saving your progress" : "");
        mLayout.addView(bye, new ViewGroup.LayoutParams(-1, -1));
        if (!save) {
            finishAfterSettings();
            return;
        }
        long until = SystemClock.uptimeMillis() + 3000;
        ui.post(new Runnable() {
            @Override public void run() {
                int state = nativeLeaveState();
                if (state == 1) {
                    finishAfterSettings();
                } else if (state == 2 || SystemClock.uptimeMillis() >= until) {
                    nativeCancelLeaveSave();
                    mLayout.removeView(bye);
                    leaving = false;
                    leaveFailure = (state == 2 ? "Autosave failed. " : "Autosave hasn't finished. ")
                            + "Stay in the game, or leave using your last save.";
                    showLeaveFailure();
                } else {
                    ui.postDelayed(this, 50);
                }
            }
        });
    }

    private void finishAfterSettings() {
        keeper.execute(() -> ui.post(this::finish));
    }

    private void showLeaveFailure() {
        if (leaveFailure == null || !resumed || isFinishing()) return;
        openMenu(gamepadId() >= 0);
        if (menuOpen()) {
            menu.showLeaveFailure(leaveFailure);
            leaveFailure = null;
        }
    }

    /** Back (the side swipe of gesture navigation, or a Back button) opens and closes the menu
     *  instead of ending the game; Leave game does that. */
    @Override
    public void onBackPressed() {
        toggleMenu(false);
    }

    /** The controller while the menu is open: the menu's, never the game's (it would get them
     *  all at once afterwards). A is A and B is B here, whatever Controller buttons says. */
    private boolean menuKey(android.view.KeyEvent e) {
        int key = e.getKeyCode();
        boolean down = e.getAction() == android.view.KeyEvent.ACTION_DOWN, up = e.getAction() == android.view.KeyEvent.ACTION_UP;
        boolean once = up && e.getRepeatCount() == 0 && !e.isCanceled();
        onUserInteraction();
        switch (key) {
            case android.view.KeyEvent.KEYCODE_DPAD_UP:
                if (down) menu.move(View.FOCUS_UP);
                return true;
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) menu.move(View.FOCUS_DOWN);
                return true;
            case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                if (down) menu.move(View.FOCUS_LEFT);
                return true;
            case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) menu.move(View.FOCUS_RIGHT);
                return true;
            case android.view.KeyEvent.KEYCODE_BUTTON_A:
            case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
            case android.view.KeyEvent.KEYCODE_ENTER:
                if (once) menu.press();
                return true;
            case android.view.KeyEvent.KEYCODE_BUTTON_B:
            case android.view.KeyEvent.KEYCODE_BACK:
            case android.view.KeyEvent.KEYCODE_ESCAPE:
                if (once && !menu.back()) closeMenu(true);
                return true;
            case android.view.KeyEvent.KEYCODE_BUTTON_START:
                if (once) closeMenu(true);
                return true;
            default:
                if (padMap.gameButton(key) == android.view.KeyEvent.KEYCODE_BUTTON_THUMBL) {
                    if (once) closeMenu(true);
                    return true;
                }
                return android.view.KeyEvent.isGamepadButton(key);  // volume and the rest: the system's
        }
    }

    /** The stick and the D-pad hat in the menu (SDL takes them otherwise): one step, then
     *  repeated while held. */
    private boolean menuMotion(android.view.MotionEvent e) {
        onUserInteraction();
        float x = e.getAxisValue(android.view.MotionEvent.AXIS_HAT_X), y = e.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y);
        if (Math.abs(x) < 0.5f && Math.abs(y) < 0.5f) {
            x = e.getAxisValue(android.view.MotionEvent.AXIS_X);
            y = e.getAxisValue(android.view.MotionEvent.AXIS_Y);
        }
        int direction = Math.abs(x) >= 0.5f && Math.abs(x) >= Math.abs(y) ? (x > 0 ? View.FOCUS_RIGHT : View.FOCUS_LEFT)
                : Math.abs(y) >= 0.5f ? (y > 0 ? View.FOCUS_DOWN : View.FOCUS_UP) : 0;
        if (direction != stickDirection) {
            stickDirection = direction;
            ui.removeCallbacks(stickRepeat);
            if (direction != 0) {
                menu.move(direction);
                ui.postDelayed(stickRepeat, 380);
            }
        }
        return true;
    }

    /** The cover goes when the game logs its first frame, or with a save chosen, when it is loaded
     *  (AUTOLOAD_COVER_MS and COVER_MAX_MS at the latest). Each poll reads only what the log gained
     *  since the last one: a window on the log's end could miss a line when a burst of mod lines
     *  followed it between two polls, and then the cover stayed for good. */
    private void poll() {
        String log = newLog();
        long now = SystemClock.uptimeMillis();
        if (firstFrameAt == 0 && log.contains(FIRST_FRAME)) firstFrameAt = now;
        for (String ended : AUTOLOAD_ENDED) autoloadEnded |= log.contains(ended);
        boolean ready = firstFrameAt != 0 && (!coverUntilLoaded || autoloadEnded
                || now - firstFrameAt > AUTOLOAD_COVER_MS) || now - coverShownAt > COVER_MAX_MS;
        if (ready) {
            holdPad = false;
            cover.animate().alpha(0).setDuration(250).withEndAction(() -> cover.setVisibility(View.GONE)).start();
            autosavesSeen = nativeAutosaves();
            speedSeen = nativeBattleSpeed() & 0xFF;
            watchNotices();
            started = true;
            if (fpsOn()) {
                fps.setVisibility(View.VISIBLE);
                showFrameRate();
            }
            ui.postDelayed(this::menuHint, 1500);
            return;
        }
        ui.postDelayed(this::poll, 300);
    }

    /** What game.log gained since the last call, after the last call's final characters. */
    private String newLog() {
        try (RandomAccessFile r = new RandomAccessFile(logFile, "r")) {
            long length = r.length();
            if (length < logRead) logRead = 0;                      // a new file
            byte[] buf = new byte[(int) Math.min(length - logRead, 1 << 20)];
            r.seek(logRead);
            r.readFully(buf);
            logRead += buf.length;
            String text = logCarry + new String(buf, StandardCharsets.UTF_8);
            logCarry = text.substring(Math.max(0, text.length() - 64));
            return text;
        } catch (IOException e) {
            return logCarry;                                        // not written yet
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!mBrokenLibraries && !watchingScreenPower) {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            // Both actions are protected system broadcasts.
            registerReceiver(screenPower, filter);
            watchingScreenPower = true;
        }
        if (companion != null && setting(EXTRA_COMPANION) != 0) companion.start();
    }

    private void updateBackgroundAudio() {
        if (!mBrokenLibraries)
            nativeAudioBackground(!resumed || !getSystemService(PowerManager.class).isInteractive());
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (achievementPopup != null) achievementPopup.visible(true);
        updateBackgroundAudio();
        showLeaveFailure();
        lastInput = SystemClock.uptimeMillis();     // back in front: someone is there
        holdScreen(true);
        ui.removeCallbacks(idleScreen);
        ui.postDelayed(idleScreen, idleScreenMs);
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (achievementPopup != null) achievementPopup.visible(false);
        updateBackgroundAudio();
        ui.removeCallbacks(idleScreen);
        releaseGameButtons();
        closeMenu(false);                           // the game must run to see Android pause it
        if (controls != null) controls.releaseAll();
        super.onPause();
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        lastInputKind = "key " + e.getKeyCode() + " from " + e.getDeviceId();
        int key = e.getKeyCode();
        if (leaving) return key != android.view.KeyEvent.KEYCODE_VOLUME_UP && key != android.view.KeyEvent.KEYCODE_VOLUME_DOWN
                || super.dispatchKeyEvent(e);
        if (menuOpen()) return menuKey(e) || super.dispatchKeyEvent(e);
        // the autoload presses the title's buttons: a player's press now could undo them
        if (holdPad && (android.view.KeyEvent.isGamepadButton(key)
                || (key >= android.view.KeyEvent.KEYCODE_DPAD_UP
                    && key <= android.view.KeyEvent.KEYCODE_DPAD_CENTER))) return true;
        // Back (a side swipe with gesture navigation) and the free button open the in-game
        // settings; SDL never sees them (Back would end the game)
        if (key == android.view.KeyEvent.KEYCODE_BACK
                || padMap.gameButton(key) == android.view.KeyEvent.KEYCODE_BUTTON_THUMBL) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP && e.getRepeatCount() == 0 && !e.isCanceled())
                openMenu(key != android.view.KeyEvent.KEYCODE_BACK
                        || (e.getSource() & android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD);
            return true;
        }
        KeyEvent mapped = padMap.remap(e);
        if (PadMap.index(key) >= 0) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) heldGameButtons.put(key, mapped);
            else if (e.getAction() == KeyEvent.ACTION_UP) heldGameButtons.remove(key);
        }
        return super.dispatchKeyEvent(mapped);
    }

    /** Releases keys with the mapping used when each was pressed. */
    private void releaseGameButtons() {
        for (int i = 0; i < heldGameButtons.size(); i++)
            super.dispatchKeyEvent(KeyEvent.changeAction(heldGameButtons.valueAt(i), KeyEvent.ACTION_UP));
        heldGameButtons.clear();
    }

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        lastInputKind = "motion " + Integer.toHexString(e.getSource()) + " from " + e.getDeviceId();
        boolean pad = e.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK)
                || e.isFromSource(android.view.InputDevice.SOURCE_GAMEPAD);
        if (pad && menuOpen()) return menuMotion(e);
        if (pad && (holdPad || leaving)) return true;   // sticks, D-pad hat
        return super.dispatchGenericMotionEvent(e);
    }

    /** A touch on the companion (Companion.Panel). */
    void companionTouched() {
        lastInputKind = "companion";
        onUserInteraction();
    }

    /** Any key, stick or touch on the game's screen, and touches on the companion. */
    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        lastInput = SystemClock.uptimeMillis();
        if (!screenHeld) {
            holdScreen(true);
            ui.removeCallbacks(idleScreen);
            ui.postDelayed(idleScreen, idleScreenMs);
        }
    }

    private void checkIdle() {
        long idle = SystemClock.uptimeMillis() - lastInput;
        if (idle < idleScreenMs) {
            android.util.Log.d(BuildInfo.LOG_TAG, "Screens kept on: input " + idle / 1000 + " s ago (" + lastInputKind + ")");
            ui.postDelayed(idleScreen, idleScreenMs - idle);
            return;
        }
        if (screenHeld) android.util.Log.i(BuildInfo.LOG_TAG, "No input for " + idleScreenMs / 1000 + " s: the screens may turn off");
        holdScreen(false);
        ui.postDelayed(idleScreen, 60_000);         // again now and then: SDL sets the flag too
    }

    /** Both screens kept on (a game: Android's timeout would pause it), or left to that timeout. */
    private void holdScreen(boolean on) {
        screenHeld = on;
        if (on) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (companion != null) companion.keepScreenOn(on);
    }

    /** The companion leaves the second screen while the game is in the background. */
    @Override
    protected void onStop() {
        if (watchingScreenPower) {
            unregisterReceiver(screenPower);
            watchingScreenPower = false;
        }
        if (companion != null) companion.stop();
        super.onStop();
    }

    /** Leaving the game ends its process: the game loop never returns to SDL's onDestroy, which
     *  would otherwise wait for it (an ANR). Saving is the game's own job (M3). */
    @Override
    protected void onDestroy() {
        if (achievementPopup != null) achievementPopup.close();
        android.os.Process.killProcess(android.os.Process.myPid());
        super.onDestroy();
    }

    private static final class GameSurface extends SDLSurface {
        private final AspectRatio aspect;
        /** Settings' Resolution: the game draws at this share of the view's size, and the display
         *  scales the picture up (SurfaceHolder.setFixedSize). 1: the view's own size. */
        private final float render;

        GameSurface(Context context, AspectRatio aspect, float render) {
            super(context);
            this.aspect = aspect;
            this.render = render > 0.2f && render < 1f ? render : 1f;
        }

        /** The buffer the game draws in, for a view this size. */
        private void drawAt(int width, int height) {
            if (render < 1f) getHolder().setFixedSize(Math.max(2, Math.round(width * render)), Math.max(2, Math.round(height * render)));
        }

        /** SDL turns a touch into the game's coordinates with the buffer's size (mWidth), so a
         *  smaller buffer needs the touch in its pixels too. */
        @Override
        public boolean onTouch(View v, android.view.MotionEvent event) {
            if (render >= 1f || getWidth() == 0 || getHeight() == 0) return super.onTouch(v, event);
            android.view.MotionEvent scaled = android.view.MotionEvent.obtain(event);
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale(mWidth / getWidth(), mHeight / getHeight());
            scaled.transform(m);
            try {
                return super.onTouch(v, scaled);
            } finally {
                scaled.recycle();
            }
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = MeasureSpec.getSize(heightSpec);
            if (aspect != AspectRatio.FILL) {
                int scale = Math.min(width / aspect.width, height / aspect.height);
                width = scale * aspect.width;
                height = scale * aspect.height;
            }
            if (width == 0 || height == 0) {
                super.onMeasure(widthSpec, heightSpec);
                return;
            }
            if (aspect != AspectRatio.FILL) {
                setMeasuredDimension(width, height);
                drawAt(width, height);
                return;
            }
            // The explicit stretch setting keeps the original surface and scales it as a View.
            int scale = Math.min(width / 3, height / 2);
            if (scale == 0) {
                super.onMeasure(widthSpec, heightSpec);
                return;
            }
            setMeasuredDimension(3 * scale, 2 * scale);
            drawAt(3 * scale, 2 * scale);
            setScaleX(width / (3f * scale));
            setScaleY(height / (2f * scale));
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            super.surfaceChanged(holder, format, width, height);
            // Match the display refresh to the game's existing 60 Hz loop when Android can.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && holder.getSurface().isValid()) {
                holder.getSurface().setFrameRate(60, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
            }
        }
    }

    static String tail(File f, int bytes) {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long len = r.length(), from = Math.max(0, len - bytes);
            byte[] buf = new byte[(int) (len - from)];
            r.seek(from);
            r.readFully(buf);
            return new String(buf, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
