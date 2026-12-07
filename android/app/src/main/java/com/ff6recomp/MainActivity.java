package com.ff6recomp;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The launcher, in FF6's menu look made modern: one of the game's own menu wallpapers behind
 * (LauncherBackdrop), Play as the gold command at the top left saying what it will do, the other
 * commands under it (Mods Options, Downloaded Mods, Save States, Settings, Game Files), and on
 * the right the party of the newest save or the page a command opened. Before the short setup
 * (game folder, preset, customize) Play leads into it.
 *
 * Play's work (the mods, the build on this device, the start) is a PlayJob in BuildService: it
 * carries on with the screen off or this screen closed, and its stages show on the right
 * whenever it runs, failed, or has a game ready.
 */
public final class MainActivity extends Activity implements PlayJob.Listener {
    private static final int REQ_GAME_TREE = 1, REQ_MODS_AND_PLAY = 2, REQ_SETUP_MODS = 4, REQ_NOTIFY = 5;
    private static final int HOME = -1, GAME = 0, PRESET = 1, READY = 2;
    private static final int PAGE_PARTY = 0, PAGE_STATES = 1, PAGE_SETTINGS = 2, PAGE_FILES = 3,
            PAGE_CONTROLS = 4;              // Settings' Controller buttons
    static final String SETUP_COMPLETE = "setup_complete", SETUP_STEP = "setup_step";
    /** Set once the welcome page is behind the player, or at the first look for anyone who used
     *  the app before it existed (an update): the welcome is for a fresh install only. */
    static final String WELCOMED = "welcomed";
    /** Developer: show the welcome page anyway (`am start ... --ez welcome true`); nothing is reset. */
    private static final String EXTRA_WELCOME = "welcome";
    /** Free storage setup asks for: the first build (DeviceBuild.FIRST_BUILD_BYTES) and room for mods. */
    private static final long SETUP_BYTES = DeviceBuild.FIRST_BUILD_BYTES + (512L << 20);
    static final String TOUCH_CONTROLS = "touch_controls", WALLPAPER = "wallpaper";
    private static final String CHECK_FOR_UPDATES = "check_for_updates";
    /** From the "Game ready" notification: start the game that is ready. */
    static final String EXTRA_START_READY = "start_ready";
    /** The older plain colors, still used by the screens that map them (ModsActivity, PresetPicker). */
    static final int BG = 0xFF101418, CARD = 0xFF1B2128, ACCENT = 0xFFE0B050, TEXT = 0xFFE8E8E8, DIM = 0xFF9AA4AE;
    private static final int HERO_TEXT = 0xFF141A3C, HERO_LINE = 0xFF3B2A06, HERO_OFF = 0xFFC8CDE4, HERO_OFF_LINE = 0xFF9EA5C4;
    /** A ready game starts by itself when the launcher comes back within this time. */
    private static final long READY_AUTOSTART_MS = 10 * 60_000;
    /** On return to the launcher, the game folder is checked again when the last check is older. */
    private static final long RECHECK_GAME_MS = 60_000;
    private static final int DONE_NOTIFICATION = 2;

    /** The backdrop's wallpaper, kept across launcher screens; the random one is chosen once a run. */
    private static Bitmap wallpaperBitmap;
    private static String wallpaperKey;
    private static int randomWallpaper = -1;
    /** The latest wallpaper asked for: a slower read for an earlier choice must not replace it. */
    private int wallpaperRequest;

    /** Reads (pages, checks, pictures) and writes (imports, repairs, loading saves) on their own threads. */
    private final ExecutorService io = Executors.newSingleThreadExecutor(), work = Executors.newSingleThreadExecutor();
    private final ExecutorService updateIo = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SteamOperations steam = new SteamOperations(this);
    private SharedPreferences prefs;
    private LauncherBackdrop backdrop;
    private boolean updateCheckStarted;
    private AppUpdate availableUpdate;

    // the main menu
    private Ff6Menu.Row hero, modsRow, downloadedRow, statesRow, settingsRow, filesRow;
    /** Settings' rows (refreshed together: one value can change another's), and its Controller buttons row. */
    private final List<SettingRow> settingRows = new ArrayList<>();
    private Ff6Menu.Row controllerRow;
    private LinearLayout hintBar;
    private LinearLayout heroCard;
    private Boolean heroLit;
    private TextView heroLine, banner, notifyValue, steamSessionValue;
    private final List<Ff6Menu.Row> rows = new ArrayList<>();
    private FrameLayout pageHost;
    private PlayProgressView progress;
    private Ff6Menu.PartyPanel partyPanel;

    // the welcome page (a fresh install's first screen)
    private boolean welcome;
    private Ff6Menu.Row welcomeBegin;

    // the setup
    private TextView gameStatus, modsStatus, setupStatus, accessNote;
    private Button setupPlay, nextButton, pickGame, backButton;
    private View setupScroll, setupFooter, setupHeading;
    private PlayProgressView setupProgress;

    private PlayJob.State job = new PlayJob.State();
    private int setupStep, page = PAGE_PARTY, gameChecks;
    private boolean checkingGame, loadingSave, repairing, resumed, invalidGame, statusError, startReadyAsked;
    private Runnable afterCheck;        // afterGameCheck: the press to run when the check ends
    private String gameMessage = "Checking the game folder…", statusMessage = "", setupMessage = "";
    private String highlightedPreset;
    /** The mod choices before setup's "Customize mods" started from the original game: put back
     *  if the player backs out of it. */
    private ArrayList<String> beforeCustomize;
    /** The verified game folder as a file path the native game can open, or null. */
    private String gamePath;
    /** What to carry on with once "All files access" is allowed: "play", "slot:N" or "file:PATH". */
    private String pendingAccess, pendingAutoload;
    /** The save to pick at the title after the Mods screen downloaded what Play needs. */
    private String autoloadNext;
    private long lastClick, lastGameCheck;
    /** Whether the game folder was readable at the last look (names and portraits need it). */
    private boolean hadAccess;
    private AlertDialog dialog;
    /** A build's question (Fast or Screen off), and Screen off's black cover. */
    private AlertDialog buildDialog;
    private android.app.Dialog darkScreen;
    private CompanionArt art;
    private CompanionData names;
    private SaveStates.Save latest;
    private boolean latestRead;
    /** The Play command's line: the newest save and the mod setup. */
    private String summary = "";
    private Configuration shownConfig;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("ff6recomp", MODE_PRIVATE);
        setupStep = Math.min(prefs.getInt(SETUP_STEP, HOME), READY);
        // before anything below writes a setting: firstRun() reads an empty store as a fresh install
        welcome = state != null ? state.getBoolean("welcome", false)
                : getIntent().getBooleanExtra(EXTRA_WELCOME, false) || firstRun();
        getIntent().removeExtra(EXTRA_WELCOME);
        if (state != null) {
            highlightedPreset = state.getString("highlighted_preset");
            page = state.getInt("page", PAGE_PARTY);
            pendingAccess = state.getString("pending_access");
            pendingAutoload = state.getString("pending_autoload");
            autoloadNext = state.getString("autoload_next");
            beforeCustomize = state.getStringArrayList("before_customize");
        }
        startReadyAsked = getIntent().getBooleanExtra(EXTRA_START_READY, false);
        getIntent().removeExtra(EXTRA_START_READY);
        shownConfig = new Configuration(getResources().getConfiguration());
        job = PlayJob.get().state();
        render();
        if (!job.running() && prefs.getBoolean(PlayJob.RUNNING_PREF, false)) {
            prefs.edit().remove(PlayJob.RUNNING_PREF).apply();
            report("Preparing stopped before it finished because Android closed the app. Press Play to carry on: "
                    + "finished work is reused.", true);
        }
        refreshGame(false);
    }

    private boolean setupDone() {
        return prefs.getBoolean(SETUP_COMPLETE, GameActivity.logFile(this).isFile());
    }

    /**
     * A fresh install: no setting saved, nothing set up, chosen, downloaded, built or played. Any
     * trace of earlier use (an update keeps the app's data) marks the player as welcomed, once,
     * so they never see the welcome page, even if they clear their mods or builds later.
     */
    private boolean firstRun() {
        if (prefs.getBoolean(WELCOMED, false)) return false;
        File own = getExternalFilesDir(null);
        File[] mods = new File(ModsPrep.root(this), "Mods").listFiles();
        boolean used = !prefs.getAll().isEmpty()
                || !getSharedPreferences("ff6companion", MODE_PRIVATE).getAll().isEmpty()
                || DeviceBuild.workDir(this).exists() || DeviceBuild.logFile(this).exists()
                || mods != null && mods.length > 0
                || own != null && (new File(own, "logs/game.log").exists() || new File(own, "states").exists()
                        || new File(own, "game/FF6.exe").exists());
        if (used) prefs.edit().putBoolean(WELCOMED, true).apply();
        return !used;
    }

    /** Busy with something Play or the pages must wait for. */
    private boolean busy() {
        return job.running() || loadingSave || repairing || steam.busy();
    }

    /** A press made while the game folder is checked (about a second on return to the launcher)
     *  runs when the check ends, instead of doing nothing. True when it was put off. */
    private boolean afterGameCheck(Runnable action) {
        if (!checkingGame) return false;
        afterCheck = action;
        report("Checking the game folder…", false);
        return true;
    }

    /** True for a second press too soon after the last (a double tap or a bouncing button). */
    private boolean debounce() {
        long now = SystemClock.uptimeMillis();
        if (now - lastClick < 400) return true;
        lastClick = now;
        return false;
    }

    private void render() {
        if (dialog != null) dialog.dismiss();
        gameStatus = modsStatus = setupStatus = accessNote = heroLine = banner = notifyValue = null;
        setupPlay = nextButton = pickGame = backButton = null;
        setupScroll = setupFooter = setupHeading = null;
        setupProgress = progress = null;
        hero = modsRow = downloadedRow = statesRow = settingsRow = filesRow = welcomeBegin = controllerRow = null;
        hintBar = null;
        settingRows.clear();
        heroCard = null;
        heroLit = null;
        partyPanel = null;
        pageHost = null;
        rows.clear();
        if (welcome) renderWelcome();
        else if (setupStep == HOME) renderHome();
        else renderSetup();
        updateState();
        focusHome();
    }

    /** The screen's base: the backdrop, with the wallpaper as soon as it is known. */
    private FrameLayout frame() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Ff6Menu.BACKDROP);
        backdrop = new LauncherBackdrop(this);
        frame.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        applyWallpaper();
        return frame;
    }

    // ---- the welcome page (a fresh install's first screen) ------------------------------------

    /**
     * What this is, what it needs (the player's own Steam copy, free storage, one long first
     * build) and one way in: Begin, into the setup's three steps. Look around first opens the main
     * menu instead (Play then leads into the setup). Seen once: either way marks the player welcomed.
     */
    private void renderWelcome() {
        FrameLayout frame = frame();
        LinearLayout root = new LinearLayout(this);
        root.setPadding(dp(28), dp(16), dp(24), dp(16));
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        // left: the greeting and the way in, centered when the screen has room
        LinearLayout left = column();
        left.setGravity(Gravity.CENTER_VERTICAL);
        left.setPadding(0, 0, dp(4), 0);
        root.addView(scroller(left), new LinearLayout.LayoutParams(0, -1, 0.46f));
        TextView hello = Ff6Menu.text(this, "WELCOME TO", 13, Ff6Menu.LABEL, true);
        hello.setLetterSpacing(0.3f);
        hello.setPadding(dp(4), 0, 0, 0);
        left.addView(hello);
        TextView brand = Ff6Menu.title(this, getString(R.string.app_name), 32);
        brand.setLetterSpacing(0.12f);
        brand.setMaxLines(1);
        brand.setAutoSizeTextTypeUniformWithConfiguration(16, 32, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        brand.setPadding(dp(4), 0, 0, 0);
        left.addView(brand, new LinearLayout.LayoutParams(-1, dp(48)));
        TextView tag = Ff6Menu.text(this, "Final Fantasy VI for Android", 15, Ff6Menu.LABEL, false);
        tag.setLetterSpacing(0.08f);
        tag.setPadding(dp(4), 0, 0, 0);
        left.addView(tag);
        left.addView(hairline(), hairlineParams());
        TextView pitch = Ff6Menu.text(this, "Your own copy of the 2015 Steam release, rebuilt to run natively on this "
                + "device. Play it as it shipped, or with the Atma Weapon mods.", 16, Ff6Menu.TEXT, false);
        pitch.setLineSpacing(0, 1.12f);
        pitch.setPadding(dp(4), 0, 0, 0);
        left.addView(pitch);

        Ff6Menu.Row begin = goldRow("Begin", "Three short steps, then the first build");
        begin.setOnClickListener(v -> {
            if (!debounce()) leaveWelcome(true);
        });
        begin.setChosen(true);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = dp(16);
        left.addView(begin, bp);
        welcomeBegin = begin;
        Ff6Menu.Row later = new Ff6Menu.Row(this, "Look around first", 17, Ff6Menu.TEXT);
        later.setOnClickListener(v -> {
            if (!debounce()) leaveWelcome(false);
        });
        later.onFocused = () -> begin.setChosen(false);
        begin.onFocused = () -> begin.setChosen(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(4);
        left.addView(later, lp);

        // right: what it takes, before the player commits to it
        LinearLayout right = column();
        right.setBackground(Ff6Menu.window(this));
        right.setPadding(dp(22), dp(14), dp(22), dp(12));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -1, 0.54f);
        rp.leftMargin = dp(20);
        root.addView(right, rp);
        LinearLayout list = column();
        right.addView(scroller(list), new LinearLayout.LayoutParams(-1, 0, 1));
        header(list, "What you need", null);
        checkItem(list, "1", Ff6Menu.GOLD, "Your copy of the game",
                "The FINAL FANTASY VI folder from Steam on your PC: the 2015 release, not the Pixel Remaster.");
        long free = freeSpace();
        TextView space = checkItem(list, "2", Ff6Menu.GOLD, "About " + gigabytes(SETUP_BYTES) + " of free space",
                free >= SETUP_BYTES ? "✓  " + Formatter.formatShortFileSize(this, free) + " free on this device."
                        : "Only " + Formatter.formatShortFileSize(this, free) + " free on this device: free up some "
                        + "space before the first build.");
        space.setTextColor(free >= SETUP_BYTES ? Ff6Menu.HP : Ff6Menu.ERROR);
        checkItem(list, "3", Ff6Menu.GOLD, "First launch builds the game",
                "Build time depends on the device. Later launches reuse the build.");
        Button help = button("How do I copy the game?");
        help.setOnClickListener(v -> {
            if (!debounce()) copyHelp();
        });
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.topMargin = dp(8);
        list.addView(help, hp);
        list.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));    // the note sits at the bottom
        TextView fine = Ff6Menu.text(this, "AtmaRecomp builds the game from your own copy.",
                12, Ff6Menu.DISABLED, false);
        fine.setPadding(0, dp(10), 0, 0);
        list.addView(fine);

        reveal(left, 0);
        reveal(list, 160);
        right.setAlpha(0f);
        right.animate().alpha(1f).setStartDelay(80).setDuration(420).start();
        setContentView(frame);
    }

    /** Off the welcome page: into the setup, or to the main menu. Either way, it is not shown again. */
    private void leaveWelcome(boolean setup) {
        if (busy()) return;
        prefs.edit().putBoolean(WELCOMED, true).apply();
        welcome = false;
        if (setup) goTo(GAME);
        else render();
    }

    /** How the game folder gets from the PC to this device, step by step. */
    private void copyHelp() {
        showDialog(Ff6Menu.dialog(this).setTitle("Copying the game to this device")
                .setMessage("AtmaRecomp builds the game from the files of your own Steam copy of FINAL FANTASY VI "
                        + "(the 2015 release).\n\n"
                        + "1.  In Steam on your PC, right-click FINAL FANTASY VI, then choose Manage › Browse local "
                        + "files.\n\n"
                        + "2.  Connect this device to the PC with a USB cable and allow File transfer on the device.\n\n"
                        + "3.  Copy that whole folder (the one with FF6.exe in it) to this device's internal storage, "
                        + "for example into a folder named Games.\n\n"
                        + "Then choose that folder in setup. A folder on an SD card does not work yet.")
                .setPositiveButton("Got it", null));
    }

    /** A checklist line: a small badge (a number or a mark), a serif title, and a line under it
     *  (returned, to update). Without a title the line is the item, in white. */
    private TextView checkItem(LinearLayout parent, String badge, int color, String title, String detail) {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(6), 0, dp(6));
        TextView mark = Ff6Menu.text(this, badge, 13, color, true);
        mark.setShadowLayer(0, 0, 0, 0);
        mark.setGravity(Gravity.CENTER);
        mark.setIncludeFontPadding(false);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(0x28000000 | color & 0xFFFFFF);
        ring.setStroke(Math.max(1, Math.round(1.5f * getResources().getDisplayMetrics().density)), color);
        mark.setBackground(ring);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(24), dp(24));
        mp.topMargin = dp(1);
        row.addView(mark, mp);
        LinearLayout col = column();
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
        cp.leftMargin = dp(12);
        row.addView(col, cp);
        if (title != null) {
            TextView t = Ff6Menu.text(this, title, 17, Ff6Menu.TEXT, true);
            t.setTypeface(Ff6Menu.SERIF);
            col.addView(t);
        }
        TextView d = Ff6Menu.text(this, detail, title == null ? 15 : 14, title == null ? Ff6Menu.TEXT : Ff6Menu.LABEL, false);
        d.setLineSpacing(0, 1.08f);
        col.addView(d);
        parent.addView(row);
        return d;
    }

    /** Content that scrolls only when the screen is too small for it, centered otherwise. */
    private ScrollView scroller(View content) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.setVerticalScrollBarEnabled(false);
        s.addView(content);
        return s;
    }

    private View hairline() {
        View line = new View(this);
        line.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0xC0D8BC74, 0x00D8BC74}));
        return line;
    }

    private LinearLayout.LayoutParams hairlineParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(10);
        return lp;
    }

    /** A column's lines come in one after another (instant when the system's animations are off). */
    private void reveal(LinearLayout group, int delay) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View v = group.getChildAt(i);
            v.setAlpha(0f);
            v.setTranslationY(dp(12));
            v.animate().alpha(1f).translationY(0).setStartDelay(delay + i * 60L).setDuration(360).start();
        }
    }

    /** Free storage where the build goes (the app's own; mods share it on nearly every device). */
    private long freeSpace() {
        return getFilesDir().getUsableSpace();
    }

    private static String gigabytes(long bytes) {
        return Math.round(bytes / 1e9) + " GB";            // the same units as Formatter's "23 GB free"
    }

    /** "512.3 MB", or "1.4 GB" from 1 GB up (1024s, as the MB figure always was). Decided on the
     *  rounded MB, so it never reads "1024.0 MB". */
    static String megabytesOrGigabytes(long bytes) {
        double mb = Math.round(bytes / 104857.6) / 10.0;
        return mb >= 1024 ? String.format(Locale.US, "%.1f GB", mb / 1024) : String.format(Locale.US, "%.1f MB", mb);
    }

    // ---- the main menu ------------------------------------------------------------------------

    private void renderHome() {
        FrameLayout frame = frame();
        LinearLayout root = new LinearLayout(this);
        root.setPadding(dp(20), dp(14), dp(20), dp(12));
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout left = column();
        root.addView(left, new LinearLayout.LayoutParams(0, -1, 0.36f));
        TextView brand = Ff6Menu.title(this, "FINAL FANTASY VI", 17);
        brand.setLetterSpacing(0.16f);
        brand.setSingleLine(true);
        brand.setEllipsize(TextUtils.TruncateAt.END);
        brand.setPadding(dp(8), 0, 0, 0);
        left.addView(brand);
        TextView tag = Ff6Menu.text(this, getString(R.string.app_name), 12, Ff6Menu.LABEL, false);
        tag.setLetterSpacing(0.08f);
        tag.setPadding(dp(8), 0, 0, 0);
        left.addView(tag);

        hero = heroRow();
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.topMargin = dp(10);
        left.addView(hero, hp);

        // the commands share the window's height, their names sized to fit any screen
        LinearLayout menu = column();
        menu.setBackground(Ff6Menu.window(this));
        menu.setPadding(dp(4), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, 0, 1);
        mp.topMargin = dp(10);
        left.addView(menu, mp);
        modsRow = row(menu, "Mods Options", () -> openMods(false, false));
        downloadedRow = row(menu, "Downloaded Mods", () -> openMods(false, true));
        statesRow = row(menu, "Save States", () -> showPage(PAGE_STATES, true));
        settingsRow = row(menu, "Settings", () -> showPage(PAGE_SETTINGS, true));
        filesRow = row(menu, "Game Files", () -> showPage(PAGE_FILES, true));

        LinearLayout right = column();
        right.setBackground(Ff6Menu.window(this));
        right.setPadding(dp(18), dp(14), dp(18), dp(12));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -1, 0.64f);
        rp.leftMargin = dp(16);
        root.addView(right, rp);
        pageHost = new FrameLayout(this);
        right.addView(pageHost, new LinearLayout.LayoutParams(-1, 0, 1));
        progress = new PlayProgressView(this, actions);
        right.addView(progress, new LinearLayout.LayoutParams(-1, 0, 1));
        banner = Ff6Menu.text(this, "", 14, Ff6Menu.TEXT, false);
        banner.setMaxLines(4);
        banner.setEllipsize(TextUtils.TruncateAt.END);
        banner.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = dp(8);
        right.addView(banner, bp);
        showBanner();
        if (hasGamepad()) right.addView(hints(), new LinearLayout.LayoutParams(-1, -2));

        setContentView(frame);
        showPage(page, false);
    }

    /** A gold card with the cursor beside it (Play, and Begin on the welcome page): its title,
     *  and a line under it saying what it will do. The card is the row's child 1, the line the card's. */
    private Ff6Menu.Row goldRow(String title, String line) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 28, HERO_TEXT);
        r.removeView(r.label);
        r.label.setShadowLayer(0, 0, 0, 0);
        r.label.setSingleLine(true);
        r.label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout card = column();
        card.setPadding(dp(18), dp(8), dp(14), dp(10));
        card.setBackground(Ff6Menu.hero(this, true));
        card.addView(r.label, new LinearLayout.LayoutParams(-1, -2));
        TextView under = Ff6Menu.text(this, line, 13, HERO_LINE, true);
        under.setShadowLayer(0, 0, 0, 0);
        under.setMaxLines(2);
        under.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(under);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
        cp.leftMargin = dp(4);
        r.addView(card, cp);
        r.setPadding(0, dp(2), dp(4), dp(2));
        return r;
    }

    /** Play: the gold card, saying what it will do. */
    private Ff6Menu.Row heroRow() {
        Ff6Menu.Row r = goldRow("Play", "");
        heroCard = (LinearLayout) r.getChildAt(1);
        heroLine = (TextView) heroCard.getChildAt(1);
        r.setOnClickListener(v -> {
            if (debounce()) return;
            choose(r);
            onHero();
        });
        r.onFocused = () -> choose(r);
        return r;
    }

    private Ff6Menu.Row row(LinearLayout parent, String title, Runnable action) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 20, Ff6Menu.TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
        lp.leftMargin = dp(6);
        r.label.setLayoutParams(lp);
        r.label.setGravity(Gravity.CENTER_VERTICAL);
        r.label.setMaxLines(1);
        r.label.setAutoSizeTextTypeUniformWithConfiguration(12, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        r.setPadding(0, dp(2), dp(10), dp(2));
        r.setOnClickListener(v -> {
            if (debounce() || busy()) return;
            PlayJob.get().clear();                  // a failure or an unstarted game gives way
            choose(r);
            action.run();
        });
        r.onFocused = () -> choose(r);
        parent.addView(r, new LinearLayout.LayoutParams(-1, 0, 1));
        rows.add(r);
        return r;
    }

    /** The controller's buttons, as small gold keys. */
    private View hints() {
        hintBar = new LinearLayout(this);
        hintBar.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        hintBar.setPadding(0, dp(6), 0, 0);
        updateHints();
        return hintBar;
    }

    /** The page's own keys: Settings changes values with left and right. */
    private void updateHints() {
        if (hintBar == null) return;
        hintBar.removeAllViews();
        if (page == PAGE_SETTINGS) hint(hintBar, "◀ ▶", "Change");
        hint(hintBar, "A", page == PAGE_CONTROLS ? "Pick a button" : "Choose");
        hint(hintBar, "B", "Back");
        hint(hintBar, "START", "Play");
    }

    private void hint(LinearLayout h, String key, String what) {
        TextView k = Ff6Menu.text(this, key, 10, HERO_TEXT, true);
        k.setShadowLayer(0, 0, 0, 0);
        GradientDrawable chip = new GradientDrawable();
        chip.setColor(0xD8D8BC74);
        chip.setCornerRadius(dp(8));
        k.setBackground(chip);
        k.setPadding(dp(6), dp(1), dp(6), dp(1));
        h.addView(k);
        TextView w = Ff6Menu.text(this, what, 12, Ff6Menu.LABEL, false);
        w.setPadding(dp(5), 0, dp(12), 0);
        w.setSingleLine(true);
        h.addView(w);
    }

    private static boolean hasGamepad() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && (d.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) return true;
        }
        return false;
    }

    /** The cursor marks the command last chosen or reached with the controller. */
    private void choose(Ff6Menu.Row chosen) {
        if (hero != null) hero.setChosen(hero == chosen);
        for (Ff6Menu.Row r : rows) r.setChosen(r == chosen);
    }

    private Ff6Menu.Row rowFor(int which) {
        switch (which) {
            case PAGE_STATES: return statesRow;
            case PAGE_SETTINGS:
            case PAGE_CONTROLS: return settingsRow;
            case PAGE_FILES: return filesRow;
            default: return hero;
        }
    }

    /** Where the controller starts: the work's own button while it shows, otherwise Play. */
    private void focusHome() {
        if (welcomeBegin != null) welcomeBegin.requestFocus();
        else if (progress != null && progress.getVisibility() == View.VISIBLE) progress.primary().requestFocus();
        else if (setupProgress != null && setupProgress.getVisibility() == View.VISIBLE) setupProgress.primary().requestFocus();
        else if (hero != null) hero.requestFocus();
        else if (setupPlay != null && setupPlay.isEnabled()) setupPlay.requestFocus();
        else if (nextButton != null && nextButton.isEnabled()) nextButton.requestFocus();
        else if (pickGame != null) pickGame.requestFocus();
    }

    /** Play's card: what pressing it does now. */
    private void onHero() {
        if (job.running()) {
            if (progress != null) progress.primary().requestFocus();
            return;
        }
        if (job.status == PlayJob.Status.READY) {
            startReady(true);
            return;
        }
        if (busy() || afterGameCheck(this::onHero)) return;
        if (!setupDone()) {
            goTo(GAME);
            return;
        }
        if (gamePath == null) {
            report(gameMessage, true);
            showPage(PAGE_FILES, true);
            return;
        }
        play(null);
    }

    private void updateHero() {
        if (hero == null) return;
        String title, line;
        boolean lit = true;
        if (job.running()) {
            title = job.canceling ? "Stopping…" : "Preparing…";
            line = job.label + (job.percent >= 0 ? "  ·  " + job.percent + "%" : "");
        } else if (job.status == PlayJob.Status.READY) {
            title = "Start game";
            line = "Ready. Press to start.";
        } else if (loadingSave || repairing) {
            title = "Play";
            line = repairing ? "Repairing game files…" : "Loading the save…";
            lit = false;
        } else if (!setupDone()) {
            title = "Set up";
            line = "Choose your game folder and a mod preset to begin";
        } else if (gamePath == null) {
            title = "Play";
            line = checkingGame ? "Checking the game folder…" : "Game folder needed: see Game Files";
            lit = false;
        } else {
            title = "Play";
            line = summary.isEmpty() ? "Start FINAL FANTASY VI" : summary;
        }
        hero.label.setText(title);
        heroLine.setText(line);
        if (heroLit == null || heroLit != lit) {
            heroLit = lit;
            hero.label.setTextColor(lit ? HERO_TEXT : HERO_OFF);
            heroLine.setTextColor(lit ? HERO_LINE : HERO_OFF_LINE);
            heroCard.setBackground(Ff6Menu.hero(this, lit));
        }
    }

    /** The page or Play's stages, the commands' state and the setup's buttons, after any change. */
    private void updateState() {
        boolean active = job.status != PlayJob.Status.IDLE, idle = !busy();
        if (progress != null) {
            pageHost.setVisibility(active ? View.GONE : View.VISIBLE);
            progress.setVisibility(active ? View.VISIBLE : View.GONE);
            if (active) progress.show(job);
        }
        for (Ff6Menu.Row r : rows) {
            r.setEnabled(idle);
            r.setFocusable(idle);
            r.label.setTextColor(idle ? Ff6Menu.TEXT : Ff6Menu.DISABLED);
        }
        updateHero();
        if (setupProgress != null) {
            setupProgress.setVisibility(active ? View.VISIBLE : View.GONE);
            setupScroll.setVisibility(active ? View.GONE : View.VISIBLE);
            setupFooter.setVisibility(active ? View.GONE : View.VISIBLE);
            setupHeading.setVisibility(active ? View.GONE : View.VISIBLE);   // the progress has its own title
            if (active) setupProgress.show(job);
        }
        boolean needAccess = setupStep == GAME && gamePath != null && !checkingGame && !canAccessGame();
        if (nextButton != null) {
            nextButton.setEnabled(idle && (setupStep != GAME || gamePath != null && !checkingGame));
            nextButton.setText(needAccess ? "Allow access" : "Next");
        }
        if (accessNote != null) accessNote.setVisibility(needAccess ? View.VISIBLE : View.GONE);
        if (setupPlay != null) setupPlay.setEnabled(idle && gamePath != null && !checkingGame);
        if (pickGame != null) {
            pickGame.setEnabled(idle && !checkingGame);
            if (gamePath == null) Ff6Menu.accent(pickGame);         // the step's one thing to do
            else Ff6Menu.plain(pickGame);
        }
        if (backButton != null) backButton.setEnabled(idle);
    }

    private void showPage(int which, boolean animate) {
        page = which;
        if (pageHost == null) return;
        pageHost.removeAllViews();
        partyPanel = null;
        notifyValue = null;
        steamSessionValue = null;
        controllerRow = null;
        settingRows.clear();
        Ff6Menu.Row row = rowFor(which);
        if (row != null) choose(row);
        switch (which) {
            case PAGE_STATES: pageStates(); break;
            case PAGE_SETTINGS: pageSettings(); break;
            case PAGE_CONTROLS: pageControls(); break;
            case PAGE_FILES: pageFiles(); break;
            default: pageParty(); break;
        }
        updateHints();
        View shown = pageHost.getChildAt(0);
        if (animate && shown != null) {
            shown.setAlpha(0f);
            shown.setTranslationX(dp(16));
            shown.animate().alpha(1f).translationX(0).setDuration(220).start();
        }
    }

    /** A page's title with a gold hairline under it, and a line of help. */
    private void header(LinearLayout col, String title, String help) {
        col.addView(Ff6Menu.title(this, title, 24));
        View line = hairline();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(6);
        col.addView(line, lp);
        if (help != null) {
            TextView h = Ff6Menu.text(this, help, 14, Ff6Menu.LABEL, false);
            h.setPadding(0, 0, 0, dp(8));
            col.addView(h);
        }
    }

    private void pageParty() {
        if (!setupDone()) {
            LinearLayout col = column();
            header(col, "Set up the game", null);
            col.addView(Ff6Menu.text(this, "Three short steps and the game is yours:", 17, Ff6Menu.TEXT, false));
            String[] steps = {"Choose your Steam FINAL FANTASY VI folder (the 2015 release).",
                    "Pick a mod preset, or play the original game.",
                    "Press Play to build the game on this device."};
            for (int i = 0; i < steps.length; i++) {
                TextView t = Ff6Menu.text(this, (i + 1) + ".  " + steps[i], 15, Ff6Menu.LABEL, false);
                t.setPadding(dp(8), dp(8), 0, 0);
                col.addView(t);
            }
            Button start = Ff6Menu.button(this, "Start setup", v -> {
                if (!debounce()) goTo(GAME);
            });
            Ff6Menu.accent(start);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
            sp.topMargin = dp(20);
            col.addView(start, sp);
            pageHost.addView(col);
            return;
        }
        Ff6Menu.PartyPanel panel = new Ff6Menu.PartyPanel(this);
        pageHost.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        partyPanel = panel;
        showParty();
        refreshParty();
    }

    private void showParty() {
        if (partyPanel == null) return;
        String empty = gamePath == null ? (checkingGame ? "Checking the game folder…" : "Choose your game folder in Game Files")
                : !canAccessGame() ? "Press Play and allow \"All files access\" to see your party here"
                : !latestRead ? "Reading your saves…" : "No saved game yet: press Play to begin";
        partyPanel.show(gamePath == null ? null : latest, art, names, empty);
    }

    /** The newest save (for the party and Play's line), the names and the portraits, read off the UI thread. */
    private void refreshParty() {
        String game = gamePath;
        if (game == null) return;
        CompanionData knownNames = names;
        CompanionArt knownArt = art;
        String profile = profilePath();
        boolean access = canAccessGame();
        background(io, () -> {
            CompanionData n = knownNames;
            CompanionArt a = knownArt;
            SaveStates.Save newest = null;
            String line = "";
            try {
                if (n == null) n = CompanionData.load(game);
                if (a == null) a = new CompanionArt(game, profile);
                newest = access ? SaveStates.latest(this, game) : null;
                line = (!access ? "" : newest == null ? "New game\n"
                        : "Last save: " + n.place(newest.map) + "  ·  " + newest.time() + "\n") + modsSummary();
            } catch (RuntimeException error) {
                Log.w(BuildInfo.LOG_TAG, "Could not read the saves", error);
            }
            CompanionData readNames = n;
            CompanionArt readArt = a;
            SaveStates.Save read = newest;
            String readLine = line;
            runOnUiThread(() -> {
                if (isDestroyed() || !game.equals(gamePath)) {
                    if (readArt != null && readArt != art) readArt.close();
                    return;
                }
                if (names == null) names = readNames;
                if (art == null) art = readArt;
                else if (readArt != art && readArt != null) readArt.close();
                latest = read;
                latestRead = true;
                summary = readLine;
                updateHero();
                showParty();
            });
        });
    }

    /** The mod setup in a few words (off the UI thread: the presets are read from assets). */
    private String modsSummary() {
        Set<String> selected = ModsPrep.loadSelection(this);
        if (selected.isEmpty()) return "Original game";
        String preset = currentPreset();
        int missing = missingMods(selected);
        String base = PresetPicker.OWN.equals(preset) || PresetPicker.KEEP.equals(preset)
                ? "Custom mods (" + selected.size() + (selected.size() == 1 ? " file)" : " files)") : preset + " preset";
        return missing > 0 ? base + "  ·  " + missing + " to download" : base;
    }

    private String profilePath() {
        File profile = new File(ModsPrep.root(this), "profile.txt");
        return profile.isFile() && !ModsPrep.loadSelection(this).isEmpty() ? profile.getAbsolutePath() : null;
    }

    private String place(SaveStates.Save s) {
        return names == null ? "" : names.place(s.map);
    }

    private void pageStates() {
        LinearLayout col = column();
        header(col, "Save States", "Choose a save to start the game there. States kept by the second screen's Save "
                + "button can be deleted with their Delete button.");
        LinearLayout list = column();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);
        if (gamePath == null) {
            list.addView(Ff6Menu.text(this, "Choose your game folder in Game Files first.", 16, Ff6Menu.TEXT, false));
            return;
        }
        list.addView(Ff6Menu.text(this, "Reading your saves…", 15, Ff6Menu.LABEL, false));
        String game = gamePath;
        CompanionData knownNames = names;
        background(io, () -> {
            List<SaveStates.Save> all = new ArrayList<>();
            CompanionData n = knownNames;
            String failure = null;
            try {
                if (n == null) n = CompanionData.load(game);
                SaveStates.Save auto = SaveStates.autosave(this);
                if (auto != null) all.add(auto);
                // the quicksave (Continue, the last slot) beside the autosave, not under five Files
                List<SaveStates.Save> slots = new ArrayList<>(SaveStates.gameSaves(game));
                if (!slots.isEmpty() && !slots.get(slots.size() - 1).empty) all.add(slots.remove(slots.size() - 1));
                all.addAll(SaveStates.kept(this));
                all.addAll(slots);
            } catch (RuntimeException error) {
                failure = PlayJob.describe(error);
            }
            CompanionData readNames = n;
            String readFailure = failure;
            runOnUiThread(() -> {
                if (isDestroyed() || page != PAGE_STATES || !list.isAttachedToWindow()) return;
                if (names == null) names = readNames;
                list.removeAllViews();
                if (readFailure != null) {
                    list.addView(Ff6Menu.text(this, "Could not read your saves. " + readFailure, 15, Ff6Menu.ERROR, false));
                } else if (all.isEmpty()) {
                    list.addView(Ff6Menu.text(this, "No saves yet. Save in the game, or with the second screen's Save "
                            + "button while playing.", 15, Ff6Menu.TEXT, false));
                }
                for (SaveStates.Save s : all) list.addView(stateRow(s));
            });
        });
    }

    private View stateRow(SaveStates.Save s) {
        String title = s.empty ? s.title + "  ·  Empty" : s.title + "  ·  " + place(s);
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 18, s.empty ? Ff6Menu.DISABLED : Ff6Menu.TEXT);
        r.label.setSingleLine(true);
        r.label.setEllipsize(TextUtils.TruncateAt.END);
        if (s.empty) {
            r.setFocusable(false);
            r.setClickable(false);
            return r;
        }
        String lead = s.party.isEmpty() ? "" : s.party.get(0).name + " Lv " + s.party.get(0).level + "  ·  ";
        String when = when(s);
        TextView sub = Ff6Menu.text(this, lead + s.time() + "  ·  " + String.format(Locale.US, "%,d gil", s.gil)
                + (when.isEmpty() ? "" : "  ·  " + when), 13, Ff6Menu.LABEL, false);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(dp(46), 0, 0, dp(6));
        LinearLayout box = column();
        box.addView(r);
        box.addView(sub);
        // a save loads at once; only a kept state (a file of ours) can be deleted, on its own button
        r.setOnClickListener(v -> {
            if (!debounce()) loadAndPlay(s);
        });
        if (s.file == null) return box;
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
        Button delete = button("Delete");
        delete.setContentDescription("Delete " + s.title);
        delete.setOnClickListener(v -> {
            if (!debounce()) confirmDelete(s);
        });
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, -2);
        dl.leftMargin = dp(10);
        line.addView(delete, dl);
        return line;
    }

    private static String when(SaveStates.Save s) {
        return s.savedAt > 0 ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(new Date(s.savedAt * 1000)) : "";
    }

    private void confirmDelete(SaveStates.Save s) {
        showDialog(Ff6Menu.dialog(this).setTitle("Delete this save state?")
                .setMessage(place(s) + "  ·  " + s.time() + (when(s).isEmpty() ? "" : "\nSaved " + when(s))
                        + "\n\nThis cannot be undone.")
                .setPositiveButton("Delete", (d, w) -> {
                    boolean gone = s.file.delete() || !s.file.exists();
                    report(gone ? "Save state deleted." : "Could not delete that save state.", !gone);
                    if (page == PAGE_STATES) showPage(PAGE_STATES, false);
                    if (statesRow != null) statesRow.requestFocus();
                    latestRead = false;
                    refreshParty();
                })
                .setNegativeButton(android.R.string.cancel, null));
    }

    private void loadAndPlay(SaveStates.Save s) {
        if (busy() || afterGameCheck(() -> loadAndPlay(s))) return;
        if (!setupDone()) {
            report("Finish the setup first.", true);
            return;
        }
        if (gamePath == null) {
            report(gameMessage, true);
            return;
        }
        if (!canAccessGame()) {
            askAccess(s.file != null ? "file:" + s.file.getAbsolutePath() : "slot:" + s.slot, null);
            return;
        }
        String game = gamePath;
        loadingSave = true;
        updateState();
        report("Loading " + s.title + "…", false);
        background(work, () -> {
            String failure = null, autoload = null;
            try {
                autoload = SaveStates.prepare(this, game, s);
            } catch (IOException | RuntimeException error) {
                failure = PlayJob.describe(error);
            }
            // the cover names the save while it loads (GameActivity.EXTRA_AUTOLOAD)
            String readFailure = failure, chosen = autoload == null || place(s).isEmpty() ? autoload
                    : autoload + "|" + place(s);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                loadingSave = false;
                updateState();
                if (readFailure != null) report("Could not load that save. " + readFailure, true);
                else play(chosen);
            });
        });
    }

    // ---- Settings -------------------------------------------------------------------------------

    /** A setting's values: what each is called, a line about each, which one is chosen now, and
     *  choosing another (saved at once; the game reads the settings when it starts). */
    private abstract static class Options {
        abstract String[] labels();

        String detail(int i) {
            return "";
        }

        abstract int index();

        abstract void set(int i);
    }

    /** One row of Settings: its name with a line about it, and its value on the right. A row with
     *  values shows ‹ › around the value while the controller is on it, and left and right change
     *  it; A or a tap opens the list of values (with a line about each), or flips a switch. An
     *  action row's A or tap does its command. */
    private final class SettingRow {
        final Ff6Menu.Row row;
        final TextView about, value;
        Options options;
        boolean toggle;
        Supplier<CharSequence> text;            // an action row's value
        Runnable action;                         // an action row's command
        BooleanSupplier enabled;                 // greyed out while false

        SettingRow(Ff6Menu.Row row, TextView about, TextView value) {
            this.row = row;
            this.about = about;
            this.value = value;
        }

        void refresh() {
            boolean on = enabled == null || enabled.getAsBoolean();
            if (row.isEnabled() != on) {
                row.setEnabled(on);
                row.setFocusable(on);
            }
            row.label.setTextColor(on ? Ff6Menu.TEXT : Ff6Menu.DISABLED);
            about.setTextColor(on ? ABOUT : Ff6Menu.DISABLED);
            value.setTextColor(on ? Ff6Menu.LABEL : Ff6Menu.DISABLED);
            if (options == null) {
                value.setText(text == null ? "" : text.get());
                return;
            }
            String[] labels = options.labels();
            int i = Math.max(0, Math.min(labels.length - 1, options.index()));
            if (!on || !row.isFocused()) {
                value.setText(labels[i]);
                return;
            }
            SpannableStringBuilder s = new SpannableStringBuilder();
            arrow(s, "‹   ", i > 0);
            s.append(labels[i]);
            arrow(s, "   ›", i < labels.length - 1);
            value.setText(s);
        }

        /** Left or right: the value before or after. The list does not wrap: the arrows show its ends. */
        void step(int by) {
            if (options == null || !row.isEnabled()) return;
            int i = options.index(), next = Math.max(0, Math.min(options.labels().length - 1, i + by));
            if (next == i) return;
            options.set(next);
            refreshSettings();
        }

        void choose() {
            if (options == null) {
                if (action != null) action.run();
            } else if (toggle) {
                options.set(1 - options.index());
                refreshSettings();
            } else {
                chooseOption(row.label.getText().toString(), options);
            }
        }
    }

    private static final int ABOUT = 0xFFA9B6DC;
    private static final String[] OFF_ON = {"Off", "On"};

    private static void arrow(SpannableStringBuilder s, String arrow, boolean lit) {
        int start = s.length();
        s.append(arrow);
        s.setSpan(new ForegroundColorSpan(lit ? Ff6Menu.GOLD : 0x40F2CF6E), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void refreshSettings() {
        for (SettingRow s : settingRows) s.refresh();
    }

    private SettingRow settingFor(View v) {
        for (SettingRow s : settingRows) if (s.row == v) return s;
        return null;
    }

    /** A group's name over its settings, in small gold capitals. */
    private void section(LinearLayout list, String name) {
        TextView t = Ff6Menu.text(this, name.toUpperCase(Locale.US), 12, Ff6Menu.GOLD, true);
        t.setLetterSpacing(0.14f);
        t.setPadding(dp(8), list.getChildCount() == 0 ? dp(4) : dp(20), 0, dp(3));
        list.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.leftMargin = dp(8);
        lp.bottomMargin = dp(2);
        list.addView(hairline(), lp);
    }

    private SettingRow settingRow(LinearLayout list, String title, String about) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 17, Ff6Menu.TEXT);
        r.removeView(r.label);
        r.label.setSingleLine(true);
        r.label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout words = column();
        words.addView(r.label, new LinearLayout.LayoutParams(-1, -2));
        TextView a = Ff6Menu.text(this, about, 13, ABOUT, false);
        a.setMaxLines(2);
        a.setEllipsize(TextUtils.TruncateAt.END);
        if (about.isEmpty()) a.setVisibility(View.GONE);
        words.addView(a, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, -2, 1);
        wp.leftMargin = dp(6);
        r.addView(words, 1, wp);
        TextView v = Ff6Menu.text(this, "", 15, Ff6Menu.LABEL, true);
        v.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(dp(300));
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-2, -2);
        vp.leftMargin = dp(12);
        r.addView(v, vp);
        r.setPadding(0, dp(5), dp(10), dp(5));
        list.addView(r, new LinearLayout.LayoutParams(-1, -2));
        SettingRow s = new SettingRow(r, a, v);
        r.setOnClickListener(x -> {
            if (!debounce() && !busy()) s.choose();
        });
        r.onFocusChange = s::refresh;
        settingRows.add(s);
        return s;
    }

    private SettingRow option(LinearLayout list, String title, String about, Options o) {
        SettingRow s = settingRow(list, title, about);
        s.options = o;
        return s;
    }

    private SettingRow toggle(LinearLayout list, String title, String about, String key, boolean fallback) {
        SettingRow s = option(list, title, about, new Options() {
            @Override String[] labels() {
                return OFF_ON;
            }

            @Override int index() {
                return prefs.getBoolean(key, fallback) ? 1 : 0;
            }

            @Override void set(int i) {
                prefs.edit().putBoolean(key, i == 1).apply();
            }
        });
        s.toggle = true;
        return s;
    }

    private SettingRow action(LinearLayout list, String title, String about, Supplier<CharSequence> text, Runnable action) {
        SettingRow s = settingRow(list, title, about);
        s.text = text;
        s.action = action;
        return s;
    }

    private void pageSettings() {
        LinearLayout col = column();
        header(col, "Settings", "Changes apply the next time the game starts.");
        ScrollView scroll = fading(new ScrollView(this));
        LinearLayout list = column();
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);

        section(list, "Display");
        option(list, "Aspect ratio", "The picture's shape on the screen", aspectOptions());
        option(list, "Resolution", "Lower is softer, but cooler and easier on the battery", resolutionOptions());
        toggle(list, "Frame rate counter", "Frames per second in the top corner while you play", GameSettings.SHOW_FPS, false);
        option(list, "Screens turn off", "How long the screens stay on without any input",
                choice(GameSettings.SCREEN_OFF));

        section(list, "Controls");
        controllerRow = action(list, "Controller buttons", "Choose which button does what in the game",
                () -> padMap().label() + "   ›", this::openControls).row;
        option(list, "Touch controls", "The on-screen buttons over the game", touchOptions());
        BooleanSupplier touch = () -> !"0".equals(prefs.getString(TOUCH_CONTROLS, "auto"));
        option(list, "Touch control size", "How big the on-screen buttons are", choice(GameSettings.TOUCH_SIZE)).enabled = touch;
        option(list, "Touch control opacity", "How solid they look over the picture", choice(GameSettings.TOUCH_OPACITY))
                .enabled = touch;
        toggle(list, "Touch vibration", "A short tick on each press", GameSettings.TOUCH_HAPTICS, true).enabled = touch;

        section(list, "Gameplay");
        option(list, "Battle speed", "Where battles start. R3 changes it in play; Auto battle runs at 4×",
                choice(GameSettings.BATTLE_SPEED));
        option(list, "Random battles", "How often they happen. The second screen changes it in play",
                encounterOptions());
        option(list, "Experience", "Times the EXP each battle gives", choice(GameSettings.EXP));
        option(list, "Autosave", "Keeps the Autosave in Save States up to date while you play", autosaveOptions());

        section(list, "Sound");
        option(list, "Game volume", "Music and sound effects, under the system volume", choice(GameSettings.VOLUME));

        section(list, "Second screen");
        toggle(list, "Companion", "Party status and quick commands on the second screen", "companion", true);

        section(list, "Launcher");
        option(list, "Menu wallpaper", "The game's menu art behind this launcher", wallpaperOptions());
        toggle(list, "Check for updates", "Look for new GitHub releases when the app opens", CHECK_FOR_UPDATES, true);
        notifyValue = action(list, "Notifications", "Build progress and \"Game ready\" while the launcher is away",
                () -> notificationsOn() ? "On" : "Off", this::notificationSettings).value;
        action(list, "Restore default settings", "Every setting here back to how it started. Mods and saves stay",
                () -> "", this::confirmDefaults);
        refreshSettings();

        String core;
        try {
            core = NativeCore.buildInfo();
        } catch (Throwable t) {
            core = "native core failed to load: " + t;
        }
        TextView about = Ff6Menu.text(this, getString(R.string.app_name) + " " + BuildInfo.versionName(this) + "\n" + core,
                12, Ff6Menu.LABEL, false);
        about.setPadding(dp(8), dp(20), 0, 0);
        list.addView(about);
    }

    /** A setting's values as a list, each with its line under it. */
    private void chooseOption(String title, Options o) {
        String[] labels = o.labels();
        CharSequence[] items = new CharSequence[labels.length];
        for (int i = 0; i < labels.length; i++) {
            String detail = o.detail(i);
            if (detail == null || detail.isEmpty()) {
                items[i] = labels[i];
                continue;
            }
            SpannableStringBuilder s = new SpannableStringBuilder(labels[i]).append('\n');
            int start = s.length();
            s.append(detail);
            s.setSpan(new RelativeSizeSpan(0.8f), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setSpan(new ForegroundColorSpan(Ff6Menu.LABEL), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            items[i] = s;
        }
        showDialog(Ff6Menu.dialog(this)
                .setTitle(title)
                .setSingleChoiceItems(items, o.index(), (d, which) -> {
                    o.set(which);
                    refreshSettings();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null));
    }

    private Options choice(GameSettings.Choice c) {
        return new Options() {
            @Override String[] labels() {
                return c.labels;
            }

            @Override String detail(int i) {
                return c.details[i];
            }

            @Override int index() {
                return Math.max(0, c.index(c.get(prefs)));
            }

            @Override void set(int i) {
                prefs.edit().putInt(c.key, c.values[i]).apply();
            }
        };
    }

    private Options aspectOptions() {
        GameActivity.AspectRatio[] ratios = GameActivity.AspectRatio.values();
        String[] labels = new String[ratios.length], details = new String[ratios.length];
        for (int i = 0; i < ratios.length; i++) {
            labels[i] = ratios[i].label;
            details[i] = ratios[i] == GameActivity.AspectRatio.ORIGINAL ? "The game's own shape, with bars at the sides"
                    : ratios[i] == GameActivity.AspectRatio.WIDESCREEN ? "Wider: more of the field at the sides"
                    : "The original picture stretched to the screen";
        }
        return new Options() {
            @Override String[] labels() {
                return labels;
            }

            @Override String detail(int i) {
                return details[i];
            }

            @Override int index() {
                return aspectRatio().ordinal();
            }

            @Override void set(int i) {
                prefs.edit().putString(GameActivity.ASPECT_RATIO, ratios[i].name()).apply();
            }
        };
    }

    /** Resolution's values with the pixels the game draws for each, on this screen at the chosen
     *  aspect ratio (GameActivity.GameSurface: "Full  ·  1620×1080"). */
    private Options resolutionOptions() {
        GameSettings.Choice c = GameSettings.RESOLUTION;
        Options plain = choice(c);
        return new Options() {
            @Override String[] labels() {
                int[] size = pictureSize();
                String[] l = new String[c.values.length];
                for (int i = 0; i < l.length; i++) {
                    l[i] = c.labels[i] + "  ·  " + Math.round(size[0] * c.values[i] / 100f) + "×"
                            + Math.round(size[1] * c.values[i] / 100f);
                }
                return l;
            }

            @Override String detail(int i) {
                return plain.detail(i);
            }

            @Override int index() {
                return plain.index();
            }

            @Override void set(int i) {
                plain.set(i);
            }
        };
    }

    /** The game's picture on this screen at full resolution, as GameActivity.GameSurface sizes it
     *  (a stretched picture is drawn at 3:2 and scaled). */
    @SuppressWarnings("deprecation")
    private int[] pictureSize() {
        android.util.DisplayMetrics m = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(m);
        int w = Math.max(m.widthPixels, m.heightPixels), h = Math.min(m.widthPixels, m.heightPixels);
        GameActivity.AspectRatio a = aspectRatio();
        int aw = a == GameActivity.AspectRatio.FILL ? 3 : a.width, ah = a == GameActivity.AspectRatio.FILL ? 2 : a.height;
        int scale = Math.max(1, Math.min(w / aw, h / ah));
        return new int[] {scale * aw, scale * ah};
    }

    private Options touchOptions() {
        String[] values = {"0", "auto", "1"};
        String[] labels = {"Never", "Without a controller", "Always"};
        String[] details = {"Play with a controller only", "Shown while no controller is connected",
                "Shown even with a controller"};
        return new Options() {
            @Override String[] labels() {
                return labels;
            }

            @Override String detail(int i) {
                return details[i];
            }

            @Override int index() {
                String now = prefs.getString(TOUCH_CONTROLS, "auto");
                for (int i = 0; i < values.length; i++) if (values[i].equals(now)) return i;
                return 1;
            }

            @Override void set(int i) {
                prefs.edit().putString(TOUCH_CONTROLS, values[i]).apply();
            }
        };
    }

    private Options encounterOptions() {
        int[] values = {0, 50, 100, 200};
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = encountersLabel(values[i]);
        String[] details = {"No random battles: explore freely", "Half as many", "As the game plays",
                "Twice as many: for leveling up"};
        return new Options() {
            @Override String[] labels() {
                return labels;
            }

            @Override String detail(int i) {
                return details[i];
            }

            @Override int index() {
                int now = prefs.getInt(GameActivity.EXTRA_ENCOUNTERS, 100);
                for (int i = 0; i < values.length; i++) if (values[i] == now) return i;
                return 2;
            }

            @Override void set(int i) {
                prefs.edit().putInt(GameActivity.EXTRA_ENCOUNTERS, values[i]).apply();
            }
        };
    }

    /** Autosave's interval (the old setting was a switch: GameSettings.autosaveMinutes reads it). */
    private Options autosaveOptions() {
        GameSettings.Choice c = GameSettings.AUTOSAVE;
        Options plain = choice(c);
        return new Options() {
            @Override String[] labels() {
                return c.labels;
            }

            @Override String detail(int i) {
                return c.details[i];
            }

            @Override int index() {
                return Math.max(0, c.index(GameSettings.autosaveMinutes(prefs)));
            }

            @Override void set(int i) {
                prefs.edit().putInt(c.key, c.values[i]).remove(GameActivity.EXTRA_AUTOSAVE).apply();
            }
        };
    }

    /** Random, each of the game's wallpapers, None; stepping through them shows each behind the launcher. */
    private Options wallpaperOptions() {
        int n = LauncherWallpaper.COUNT;
        String[] labels = new String[n + 2], values = new String[n + 2];
        labels[0] = "Random";
        values[0] = "random";
        for (int i = 0; i < n; i++) {
            labels[i + 1] = "Wallpaper " + (i + 1);
            values[i + 1] = String.valueOf(i);
        }
        labels[n + 1] = "None";
        values[n + 1] = "off";
        return new Options() {
            @Override String[] labels() {
                return labels;
            }

            @Override String detail(int i) {
                return i == 0 ? "A different one each time the launcher starts" : "";
            }

            @Override int index() {
                String now = prefs.getString(WALLPAPER, "random");
                for (int i = 0; i < values.length; i++) if (values[i].equals(now)) return i;
                return 0;
            }

            @Override void set(int i) {
                prefs.edit().putString(WALLPAPER, values[i]).apply();
                if (i == 0) randomWallpaper = new Random().nextInt(n);
                applyWallpaper();
            }
        };
    }

    /** Random battles in percent of the game's own: Normal, Half, None, Double, then Normal. The
     *  companion changes them for one session (src/host/ff6_companion.c, encounters_frame). */
    static int nextEncounters(int rate) {
        return rate == 100 ? 50 : rate == 50 ? 0 : rate == 0 ? 200 : 100;
    }

    static String encountersLabel(int rate) {
        return rate == 0 ? "None" : rate == 50 ? "Half" : rate == 200 ? "Double" : "Normal";
    }

    /** A setting: its name, its value on the right; choosing it changes the value in place. */
    private TextView setting(LinearLayout list, String title, String value, Consumer<TextView> action) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 18, Ff6Menu.TEXT);
        r.label.setSingleLine(true);
        r.label.setEllipsize(TextUtils.TruncateAt.END);
        TextView v = Ff6Menu.text(this, value, 15, Ff6Menu.LABEL, true);
        v.setGravity(Gravity.END);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(dp(280));
        r.addView(v, new LinearLayout.LayoutParams(-2, -2));
        r.setOnClickListener(x -> {
            if (!debounce() && !busy()) action.accept(v);
        });
        list.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return v;
    }

    // ---- Controller buttons ---------------------------------------------------------------------

    /** What each of the game's functions does (PadMap.FUNCTIONS). */
    private static final String[] FUNCTION_ABOUT = {"Talk, search and choose", "Go back",
            "The hint banner on the field, Auto battle in battles", "Open the main menu",
            "Depends on the screen", "Depends on the screen", "Depends on the screen", "Depends on the screen", "",
            "Battle speed, 1× to 4×"};

    private PadMap padMap() {
        return PadMap.parse(prefs.getString(PadMap.PREF, ""));
    }

    /** Settings' Controller buttons: each of the game's functions with its button. Choosing one
     *  waits for the button to press (captureButton). */
    private void pageControls() {
        LinearLayout col = column();
        TextView up = Ff6Menu.text(this, "‹  Settings", 14, Ff6Menu.LABEL, true);
        up.setPadding(0, 0, dp(16), dp(4));
        up.setOnClickListener(v -> backToSettings());
        col.addView(up, new LinearLayout.LayoutParams(-2, -2));
        header(col, "Controller buttons", "Choose a function, then press its new button. The function that had that "
                + "button takes the old one. The launcher's own menus keep A and B.");
        ScrollView scroll = fading(new ScrollView(this));
        LinearLayout list = column();
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);
        for (int f = 0; f < PadMap.BUTTONS.length; f++) {
            if (PadMap.FUNCTIONS[f].isEmpty()) continue;
            int function = f;
            action(list, PadMap.FUNCTIONS[f], FUNCTION_ABOUT[f], () -> buttonValue(function), () -> captureButton(function));
        }
        action(list, "Standard layout", "Every function back on its own button",
                () -> padMap().isDefault() ? "In use" : "", () -> {
                    if (padMap().isDefault()) {
                        report("The buttons already have the standard layout.", false);
                        return;
                    }
                    prefs.edit().remove(PadMap.PREF).apply();
                    refreshSettings();
                    report("Controller buttons are back to the standard layout.", false);
                });
        refreshSettings();
    }

    /** "Y", or a moved function's standard button and the new one: "Y → X". */
    private CharSequence buttonValue(int function) {
        int b = padMap().button(function);
        if (b == PadMap.BUTTONS[function]) return PadMap.name(b);
        SpannableStringBuilder s = new SpannableStringBuilder(PadMap.BUTTON_NAMES[function] + "  →  ");
        s.setSpan(new ForegroundColorSpan(ABOUT), 0, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int start = s.length();
        s.append(PadMap.name(b));
        s.setSpan(new ForegroundColorSpan(Ff6Menu.GOLD), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    /** A list that fades out where it scrolls under the page's title, and at the bottom. */
    private ScrollView fading(ScrollView scroll) {
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(28));
        return scroll;
    }

    /** From Settings: the controller lands on the first function. */
    private void openControls() {
        showPage(PAGE_CONTROLS, true);
        if (!settingRows.isEmpty()) settingRows.get(0).row.requestFocus();
    }

    private void backToSettings() {
        showPage(PAGE_SETTINGS, true);
        if (controllerRow != null) controllerRow.requestFocus();
    }

    private void captureButton(int function) {
        padMap().capture(this, function, button -> assignButton(function, button), this::showDialog);
    }

    /** The function on this button; the function that had it takes the old one (PadMap.assign). */
    private void assignButton(int function, int button) {
        PadMap map = padMap();
        int old = map.button(function);
        if (old == button) {
            report(PadMap.shortName(function) + " stays on " + PadMap.name(button) + ".", false);
            return;
        }
        int other = PadMap.index(map.gameButton(button));
        map.assign(function, button);
        prefs.edit().putString(PadMap.PREF, map.toString()).apply();
        refreshSettings();
        String moved = other < 0 || PadMap.FUNCTIONS[other].isEmpty() ? ""
                : " " + PadMap.shortName(other) + " moved to " + PadMap.name(old) + ".";
        report(PadMap.shortName(function) + " is on " + PadMap.name(button) + " now." + moved, false);
    }

    private static int wallpaperIndex(String choice) {
        try {
            return Math.max(0, Math.min(LauncherWallpaper.COUNT - 1, Integer.parseInt(choice)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** The game's own menu wallpaper behind the launcher (read from main.obb, never shipped). */
    private void applyWallpaper() {
        if (backdrop == null) return;
        int request = ++wallpaperRequest;
        String choice = prefs.getString(WALLPAPER, "random");
        if ("off".equals(choice) || gamePath == null) {
            backdrop.setWallpaper(null);
            return;
        }
        if (randomWallpaper < 0) randomWallpaper = new Random().nextInt(LauncherWallpaper.COUNT);
        int index = "random".equals(choice) ? randomWallpaper : wallpaperIndex(choice);
        String profile = profilePath(), game = gamePath;
        String key = index + "|" + game + "|" + profile + "|" + (profile == null ? 0 : new File(profile).lastModified());
        if (key.equals(wallpaperKey) && wallpaperBitmap != null) {
            backdrop.setWallpaper(wallpaperBitmap);
            return;
        }
        background(io, () -> {
            Bitmap b = LauncherWallpaper.load(this, game, profile, index);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (b != null) {
                    wallpaperKey = key;
                    wallpaperBitmap = b;
                }
                if (request == wallpaperRequest && backdrop != null) backdrop.setWallpaper(b);
            });
        });
    }

    private boolean notificationsOn() {
        boolean allowed = Build.VERSION.SDK_INT < 33
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
        return allowed && getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    /** Build progress and "Game ready" need notifications: ask once, then the system's page. */
    private void notificationSettings() {
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked_notifications", false)
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            askNotifications();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        } catch (ActivityNotFoundException error) {
            report("This device has no notification settings page for apps.", true);
        }
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT < 33 || prefs.getBoolean("asked_notifications", false)
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED) return;
        prefs.edit().putBoolean("asked_notifications", true).apply();
        requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(req, permissions, results);
        if (notifyValue != null) notifyValue.setText(notificationsOn() ? "On" : "Off");
    }

    private void confirmDefaults() {
        showDialog(Ff6Menu.dialog(this).setTitle("Restore default settings?")
                .setMessage("Every setting on this page goes back to its default: display, controls and controller "
                        + "buttons, gameplay, sound, the second screen and launcher settings. Your mods and saves are not touched.")
                .setPositiveButton("Restore", (d, w) -> {
                    SharedPreferences.Editor e = prefs.edit().remove("companion").remove(GameActivity.EXTRA_ENCOUNTERS)
                            .remove(GameActivity.ASPECT_RATIO).remove(TOUCH_CONTROLS)
                            .remove(PadMap.PREF).remove(WALLPAPER).remove(CHECK_FOR_UPDATES);
                    GameSettings.clear(e);
                    e.apply();
                    applyWallpaper();
                    report("Settings are back to their defaults.", false);
                    showPage(PAGE_SETTINGS, false);
                    if (settingsRow != null) settingsRow.requestFocus();
                })
                .setNegativeButton(android.R.string.cancel, null));
    }

    private void pageFiles() {
        LinearLayout col = column();
        header(col, "Game Files", null);
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = column();
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);
        gameStatus = Ff6Menu.text(this, gameMessage, 15, invalidGame ? Ff6Menu.ERROR : Ff6Menu.TEXT, false);
        gameStatus.setPadding(dp(8), 0, 0, dp(8));
        list.addView(gameStatus);
        setting(list, "Choose game folder", gamePath == null ? "Not set" : new File(gamePath).getName(), v -> pickGameFolder());
        setting(list, "Download from Steam…", "2015 release", v -> fromSteam(false));
        setting(list, "Repair from Steam", "Verify the base game", v -> fromSteam(true));
        setting(list, "Steam achievements", "Automatic sync", v -> steamAchievements());
        setting(list, "Steam Cloud saves", "Import or upload", v -> steamCloud());
        steamSessionValue = setting(list, "", "", v -> changeSteamSession());
        refreshSteamAccount();
        setting(list, setupDone() ? "Run setup again" : "Run setup", "", v -> goTo(GAME));
        TextView size = setting(list, "Repair game files", "", v -> confirmRepair());
        setting(list, "Download build log", "", v -> downloadLog("Build log", DeviceBuild.logFile(this)));
        setting(list, "Download game log", "", v -> downloadLog("Game log", GameActivity.logFile(this)));
        TextView about = Ff6Menu.text(this, "Repair deletes the downloaded mods and their extracted files, so the original "
                + "game plays until you choose mods again. Your saves are kept.", 13, Ff6Menu.LABEL, false);
        about.setPadding(dp(8), dp(10), 0, 0);
        list.addView(about);
        background(io, () -> {
            long bytes = treeSize(ModsPrep.root(this));
            runOnUiThread(() -> {
                if (!isDestroyed()) size.setText(bytes == 0 ? "No mods" : (bytes < 1 << 20
                        ? Formatter.formatShortFileSize(this, bytes) : megabytesOrGigabytes(bytes)) + " of mods");
            });
        });
    }

    void refreshSteamAccount() {
        if (steamSessionValue == null || isFinishing() || isDestroyed()) return;
        boolean signedIn = steam.signedIn();
        Ff6Menu.Row row = (Ff6Menu.Row) steamSessionValue.getParent();
        row.label.setText(signedIn ? "Sign out of Steam" : "Sign in to Steam");
        steamSessionValue.setText(signedIn ? "End this session" : "Scan with Steam Guard");
    }

    private void changeSteamSession() {
        if (steam.signedIn()) {
            steam.signOut();
            refreshSteamAccount();
            report("Steam session ended.", false);
            return;
        }
        steam.run("Sign in to Steam", (session, progress) -> "Signed in to Steam.", (result, ok) -> {
            report(result, !ok);
            updateState();
        });
        updateState();
    }

    private void fromSteam(boolean repair) {
        if (busy()) return;
        File storage = getExternalFilesDir(null);
        if (storage == null) {
            report("Device storage is unavailable.", true);
            return;
        }
        String selected = gamePath;
        if (selected == null) {
            String tree = prefs.getString("game_tree", null);
            if (repair && tree != null) selected = treeToPath(tree);
        }
        File managed = new File(storage, "game"), target = selected == null ? managed : new File(selected);
        if (!target.equals(managed) && !Environment.isExternalStorageManager()) {
            report("Allow file access or choose a folder AtmaRecomp can write to.", true);
            return;
        }
        String title = repair ? "Repair from Steam" : "Download from Steam";
        showDialog(Ff6Menu.dialog(this).setTitle(title)
                .setMessage((repair ? "Verify the original game files and repair missing or damaged data."
                        : "Download the 2015 FINAL FANTASY VI from your Steam library.")
                        + "\n\nYour mods and saves stay in place. Steam may ask you to scan a QR code.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton(repair ? "Verify and repair" : "Continue", (d, w) -> {
                    steam.run(title, (session, progress) -> SteamGameFiles.install(session, target, progress), (result, ok) -> {
                        if (ok) {
                            if (target.equals(managed)) prefs.edit().remove("game_tree").apply();
                            refreshGame(false);
                        }
                        report(result, !ok);
                        updateState();
                    });
                    updateState();
                }));
    }

    private void steamAchievements() {
        if (busy()) return;
        boolean signedIn = steam.signedIn();
        AlertDialog.Builder dialog = Ff6Menu.dialog(this).setTitle("Steam achievements")
                .setMessage("After you sign in, achievements appear while you play and sync automatically. "
                        + "If Steam is unavailable, queued unlocks sync when you reconnect to the same account.");
        if (signedIn) dialog.setPositiveButton("Close", null);
        else dialog.setNegativeButton("Cancel", null)
                .setPositiveButton("Sign in to Steam", (d, w) -> changeSteamSession());
        showDialog(dialog);
    }

    private void steamCloud() {
        if (busy()) return;
        if (!canAccessGame()) {
            report("Choose a verified game folder before using Steam Cloud.", true);
            return;
        }
        String folder = gamePath;
        showDialog(Ff6Menu.dialog(this).setTitle("Steam Cloud saves")
                .setMessage("Choose which copy of the game's saves to keep. A different copy is backed up before replacement. "
                        + "Launcher Save States stay on this device.")
                .setNeutralButton("Cancel", null)
                .setNegativeButton("Use Steam copy", (d, w) -> transferSteamSave(folder, false))
                .setPositiveButton("Upload local copy", (d, w) -> transferSteamSave(folder, true)));
    }

    private void transferSteamSave(String folder, boolean upload) {
        steam.run("Steam Cloud saves", (session, progress) -> {
            progress.step("Checking local and Steam Cloud saves…");
            return SteamCloudSaves.transfer(this, session, folder, upload);
        }, (result, ok) -> {
            if (ok && !upload) {
                latestRead = false;
                refreshParty();
                if (page == PAGE_STATES) showPage(page, false);
            }
            report(result, !ok);
            updateState();
        });
        updateState();
    }

    /** A copy of a log in Download/AtmaRecomp for a bug report. */
    private void downloadLog(String title, File file) {
        if (!file.isFile() || file.length() == 0) {
            report("The " + title.toLowerCase(Locale.US) + " is empty: nothing to download yet.", false);
            return;
        }
        String appName = getString(R.string.app_name);
        String directory = android.os.Environment.DIRECTORY_DOWNLOADS + "/" + appName;
        String name = appName + " " + title.toLowerCase(Locale.US) + " "
                + new java.text.SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.US).format(new Date()) + ".txt";
        background(io, () -> {
            String failure = null;
            android.content.ContentResolver cr = getContentResolver();
            Uri uri = null;
            try {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, directory);
                v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
                uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new IOException("Android did not create the file.");
                try (java.io.InputStream in = new java.io.FileInputStream(file);
                     java.io.OutputStream out = cr.openOutputStream(uri)) {
                    if (out == null) throw new IOException("Android did not open the file.");
                    byte[] buf = new byte[1 << 16];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                }
                v.clear();
                v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(uri, v, null, null);
            } catch (IOException | RuntimeException error) {
                failure = PlayJob.describe(error);
                if (uri != null) try { cr.delete(uri, null, null); } catch (RuntimeException ignored) { }
            }
            String readFailure = failure;
            runOnUiThread(() -> report(readFailure == null ? title + " saved to " + directory + "/" + name + "."
                    : "Could not save the " + title.toLowerCase(Locale.US) + ". " + readFailure, readFailure != null));
        });
    }

    /** A log's end in a scrolling dialog, with Copy for a bug report. */
    private void showLog(String title, File file) {
        background(io, () -> {
            String text = file.isFile() ? GameActivity.tail(file, 24 * 1024).trim() : "";
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                TextView t = Ff6Menu.text(this, text.isEmpty() ? "Nothing here yet." : text, 11, Ff6Menu.TEXT, false);
                t.setTypeface(Typeface.MONOSPACE);
                t.setShadowLayer(0, 0, 0, 0);
                t.setTextIsSelectable(true);
                t.setPadding(dp(18), dp(8), dp(18), dp(8));
                ScrollView sv = new ScrollView(this);
                sv.addView(t);
                sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
                AlertDialog.Builder b = Ff6Menu.dialog(this).setTitle(title).setView(sv)
                        .setPositiveButton("Close", null);
                if (!text.isEmpty()) b.setNeutralButton("Copy", (d, w) -> {
                    getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(title, text));
                    report(title + " copied.", false);
                });
                showDialog(b);
            });
        });
    }

    private void confirmRepair() {
        showDialog(Ff6Menu.dialog(this).setTitle("Repair game files?")
                .setMessage("Every downloaded mod and its extracted files are deleted, and the game runs without mods "
                        + "until you choose some again. Your saves are not touched.")
                .setPositiveButton("Repair", (d, w) -> repair())
                .setNegativeButton(android.R.string.cancel, null));
    }

    /** Mods never change the game folder (they are overlays in app storage): removing them, the
     *  selection and the profile is the repair. The game folder is checked again. */
    private void repair() {
        if (busy()) return;
        PlayJob.get().clear();
        repairing = true;
        updateState();
        report("Repairing…", false);
        background(work, () -> {
            File root = ModsPrep.root(this);
            boolean removed = true;
            for (String name : new String[] {"Mods", "Patches", "cache", "profile.txt"}) {
                File file = new File(root, name);
                ModsPrep.deleteTree(file);
                removed &= !file.exists();
            }
            boolean reset = ModsPrep.saveSelection(this, Collections.emptySet());
            boolean ok = removed && reset;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                repairing = false;
                art = null;
                report(ok ? "Mods removed. The original game is selected; your saves are kept."
                        : "Repair could not remove all mod files or reset the selection. Try again.", !ok);
                refreshGame(false);
                if (page == PAGE_FILES) showPage(PAGE_FILES, false);
                if (filesRow != null) filesRow.requestFocus();
            });
        });
    }

    private static long treeSize(File f) {
        File[] kids = f.listFiles();
        if (kids == null) return f.isFile() ? f.length() : 0;
        long n = 0;
        for (File k : kids) n += treeSize(k);
        return n;
    }

    /** Work off the UI thread; quietly dropped once the screen is gone. */
    private static void background(ExecutorService executor, Runnable task) {
        try {
            executor.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException closed) {
            // the launcher closed
        }
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }

    // ---- first-run setup ----------------------------------------------------------------------

    private void renderSetup() {
        FrameLayout frame = frame();
        LinearLayout root = column();
        root.setBackground(Ff6Menu.window(this));
        root.setPadding(dp(26), dp(16), dp(26), dp(12));
        FrameLayout.LayoutParams wp = new FrameLayout.LayoutParams(-1, -1);
        wp.setMargins(dp(36), dp(16), dp(36), dp(16));
        frame.addView(root, wp);

        LinearLayout steps = new LinearLayout(this);
        steps.setGravity(Gravity.CENTER_VERTICAL);
        String[] names = {"Game folder", "Preset", "Play"};
        for (int i = 0; i < names.length; i++) {
            if (i > 0) {
                View line = new View(this);
                line.setBackgroundColor(i <= setupStep ? Ff6Menu.GOLD : 0x50D8BC74);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), Math.max(1, dp(2)));
                lp.setMargins(dp(8), 0, dp(8), 0);
                steps.addView(line, lp);
            }
            TextView t = Ff6Menu.text(this, (i < setupStep ? "✓ " : (i + 1) + "  ") + names[i], 13,
                    i == setupStep ? Ff6Menu.GOLD : i < setupStep ? Ff6Menu.TEXT : Ff6Menu.DISABLED, i == setupStep);
            steps.addView(t);
        }
        root.addView(steps);
        String[] headings = {"Choose your game folder", "Choose a preset", "Ready to play"};
        TextView heading = Ff6Menu.title(this, headings[setupStep], 26);
        heading.setPadding(0, dp(6), 0, dp(4));
        root.addView(heading);
        setupHeading = heading;

        LinearLayout contents = column();
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(contents);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setupScroll = scroll;
        setupProgress = new PlayProgressView(this, actions);
        root.addView(setupProgress, new LinearLayout.LayoutParams(-1, 0, 1));
        setupStatus = text(setupMessage, 14, Ff6Menu.TEXT);
        setupStatus.setMaxLines(4);
        setupStatus.setEllipsize(TextUtils.TruncateAt.END);
        setupStatus.setVisibility(setupMessage.isEmpty() ? View.GONE : View.VISIBLE);
        root.addView(setupStatus);

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        setupFooter = footer;
        if (setupStep > GAME) {
            backButton = button("Back");
            backButton.setOnClickListener(v -> {
                if (!debounce()) goTo(setupStep - 1);
            });
            footer.addView(backButton);
        } else {
            backButton = button("Cancel");
            backButton.setOnClickListener(v -> {
                if (!debounce()) goTo(HOME);
            });
            footer.addView(backButton);
        }
        footer.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        if (setupStep < READY) {
            nextButton = button("Next");
            Ff6Menu.accent(nextButton);
            nextButton.setOnClickListener(v -> {
                if (!debounce()) nextStep();
            });
            footer.addView(nextButton, spaced());
        } else {
            setupPlay = button("Play");
            Ff6Menu.accent(setupPlay);
            setupPlay.setOnClickListener(v -> {
                if (!debounce()) play(null);
            });
            footer.addView(setupPlay, spaced());
        }
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(-1, -2);
        fp.topMargin = dp(8);
        root.addView(footer, fp);

        switch (setupStep) {
            case GAME:
                String[] how = {"On your PC, in Steam: right-click FINAL FANTASY VI › Manage › Browse local files.",
                        "Copy that whole folder to this device's internal storage, for example into Games.",
                        "Press Choose game folder, open the folder you copied, then Use this folder › Allow."};
                for (int i = 0; i < how.length; i++) checkItem(contents, String.valueOf(i + 1), Ff6Menu.GOLD, null, how[i]);
                LinearLayout pick = new LinearLayout(this);
                pick.setGravity(Gravity.CENTER_VERTICAL);
                pickGame = button("Choose game folder");
                pickGame.setOnClickListener(v -> {
                    if (!debounce()) pickGameFolder();
                });
                pick.addView(pickGame);
                Button steamDownload = button("Download from Steam…");
                steamDownload.setOnClickListener(v -> { if (!debounce()) fromSteam(false); });
                pick.addView(steamDownload, spaced());
                Button help = button("Help copying");
                help.setOnClickListener(v -> {
                    if (!debounce()) copyHelp();
                });
                pick.addView(help, spaced());
                LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-2, -2);
                pp.topMargin = dp(8);
                contents.addView(pick, pp);
                gameStatus = text("", 15, Ff6Menu.LABEL);
                gameStatus.setPadding(0, dp(8), 0, 0);
                contents.addView(gameStatus);
                showGameStatus();
                accessNote = text("One more thing: the game reads its files straight from that folder, so Android asks "
                        + "you to allow \"All files access\" for AtmaRecomp. Press Allow access.", 15, Ff6Menu.GOLD);
                contents.addView(accessNote);
                break;
            case PRESET:
                // a first setup with nothing chosen yet opens on a preset, so its pictures show first
                if (highlightedPreset == null) highlightedPreset = !setupDone() && ModsPrep.loadSelection(this).isEmpty()
                        ? firstPreset() : currentPreset();
                new PresetPicker(this, io, contents, highlightedPreset, !ModsPrep.loadSelection(this).isEmpty(),
                        name -> highlightedPreset = name);
                break;
            case READY:
                // what Play does, in the stages its progress shows (Mods, Build, Start)
                TextView press = text("Press Play to get started", 16, Ff6Menu.TEXT);
                contents.addView(press);
                modsStatus = checkItem(contents, "1", Ff6Menu.GOLD, "Get your mods ready", "");
                refreshMods();
                boolean built = DeviceBuild.hasLibrary(this);
                checkItem(contents, "2", Ff6Menu.GOLD, built ? "Check the game build" : "Build the game",
                        built ? "Already built on this device: a few seconds."
                        : "Build time depends on this device. Choose Fast or Screen off when it starts.");
                checkItem(contents, "3", Ff6Menu.GOLD, "Start FINAL FANTASY VI", "Your saves stay in your game folder.");
                long free = freeSpace();
                if (!built && free < SETUP_BYTES) {
                    checkItem(contents, "!", Ff6Menu.ERROR, "Low on space", "Only " + Formatter.formatShortFileSize(this, free)
                            + " is free, and the first build needs about " + gigabytes(SETUP_BYTES)
                            + ". Free up some space first.").setTextColor(Ff6Menu.ERROR);
                }
                break;
        }
        setContentView(frame);
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(10);
        return lp;
    }

    private GameActivity.AspectRatio aspectRatio() {
        return GameActivity.AspectRatio.read(prefs.getString(GameActivity.ASPECT_RATIO, null));
    }

    private void goTo(int step) {
        if (busy()) return;
        PlayJob.get().clear();
        setupStep = step;
        setupMessage = "";
        if (step == HOME) prefs.edit().remove(SETUP_STEP).apply();
        else prefs.edit().putInt(SETUP_STEP, step).apply();
        render();
    }

    private void nextStep() {
        if (setupStep == GAME && gamePath != null) {
            // asked here, while the folder is on the player's mind, not as a surprise at Play; the
            // step's note already says why, so the system page is the one thing left to do
            if (canAccessGame()) goTo(PRESET);
            else openAccessSettings("setup", null);
        } else if (setupStep == PRESET) {
            ArrayList<String> before = new ArrayList<>(ModsPrep.loadSelection(this));
            if (!applyPreset()) return;
            // a preset is complete as it is; "Customize mods" goes through the groups one at a time
            if (PresetPicker.OWN.equals(highlightedPreset)) {
                beforeCustomize = before;
                openSetupMods();
            } else {
                goTo(READY);
            }
        }
    }

    private String currentPreset() {
        Set<String> saved = ModsPrep.loadSelection(this);
        if (saved.isEmpty()) return PresetPicker.OWN;
        AtmaOrder order = AtmaOrder.get(this);
        for (var entry : AtmaPresets.get(this).presets.entrySet()) {
            if (saved.equals(order.preset(entry.getValue()))) return entry.getKey();
        }
        return PresetPicker.KEEP;
    }

    private String firstPreset() {
        var names = AtmaPresets.get(this).presets.keySet();
        return names.isEmpty() ? PresetPicker.OWN : names.iterator().next();
    }

    private boolean applyPreset() {
        if (PresetPicker.KEEP.equals(highlightedPreset)) return true;
        var values = AtmaPresets.get(this).presets.get(highlightedPreset);
        Set<String> selection = values == null ? Collections.emptySet() : AtmaOrder.get(this).preset(values);
        if (!selection.equals(ModsPrep.loadSelection(this)) && !ModsPrep.saveSelection(this, selection)) {
            report("Could not save your mod choices. Check available storage.", true);
            return false;
        }
        return true;
    }

    private void pickGameFolder() {
        if (busy() || afterGameCheck(this::pickGameFolder)) return;
        open(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_GAME_TREE, "This device has no folder picker.");
    }

    private void open(Intent intent, int request, String missing) {
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException error) {
            report(missing, true);
        }
    }

    private void openSetupMods() {
        if (busy()) return;
        Intent intent = new Intent(this, ModsActivity.class).putExtra(ModsActivity.EXTRA_SETUP, true);
        if (canAccessGame()) intent.putExtra(ModsActivity.EXTRA_GAME, gamePath);
        startActivityForResult(intent, REQ_SETUP_MODS);
    }

    /** A message under the page (or the setup); errors stay, the rest fades after a while. */
    private void report(String message, boolean error) {
        if (setupStep == HOME) {
            statusMessage = message;
            statusError = error;
            showBanner();
        } else {
            setupMessage = message;
            if (setupStatus != null) {
                setupStatus.setText(message);
                setupStatus.setTextColor(error ? Ff6Menu.ERROR : Ff6Menu.TEXT);
                setupStatus.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
            }
        }
        if (!error && !message.isEmpty()) ui.postDelayed(() -> {
            if (message.equals(setupStep == HOME ? statusMessage : setupMessage)) report("", false);
        }, 8000);
    }

    private void showBanner() {
        if (banner == null) return;
        banner.setText(statusMessage);
        banner.setVisibility(statusMessage.isEmpty() ? View.GONE : View.VISIBLE);
        GradientDrawable b = new GradientDrawable();
        b.setColor(statusError ? 0x40FF5A50 : 0x26F2CF6E);
        b.setStroke(Math.max(1, dp(1)), statusError ? 0x90FF8A80 : 0x60D8BC74);
        b.setCornerRadius(dp(8));
        banner.setBackground(b);
    }

    /** One dialog at a time: a new one replaces any still showing (no stacks from fast taps). */
    private AlertDialog showDialog(AlertDialog.Builder b) {
        if (isFinishing() || isDestroyed()) return null;
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        dialog = Ff6Menu.show(b);
        return dialog;
    }

    private void confirmStop() {
        if (!job.running() || job.canceling) return;
        showDialog(Ff6Menu.dialog(this).setTitle("Stop preparing the game?")
                .setMessage(job.stage == PlayJob.BUILD
                        ? "The build stops now. Steps that already finished are kept, so the next Play does not "
                        + "repeat them."
                        : "Downloads and extraction stop now. Finished files are kept.")
                .setPositiveButton("Stop", (d, w) -> PlayJob.get().cancel())
                .setNegativeButton("Keep going", null));
    }

    private final PlayProgressView.Actions actions = new PlayProgressView.Actions() {
        @Override public void stop() {
            confirmStop();
        }

        @Override public void retry() {
            if (debounce()) return;
            PlayJob.Request last = PlayJob.get().lastRequest();
            PlayJob.get().clear();
            play(last == null ? null : last.autoload());
        }

        @Override public void log() {
            showLog("Build log", DeviceBuild.logFile(MainActivity.this));
        }

        @Override public void start() {
            if (!debounce()) startReady(true);
        }

        @Override public void dismiss() {
            PlayJob.get().clear();
            focusHome();
        }
    };

    // ---- the controller ------------------------------------------------------------------------

    private boolean inside(View parent, View child) {
        for (ViewParent p = child == null ? null : child.getParent(); p != null; p = p.getParent()) {
            if (p == parent) return true;
        }
        return false;
    }

    /** A controller works the menus: A chooses, B goes back, Start plays; left and right move
     *  between the commands and the page. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int key = e.getKeyCode();
        View focus = getCurrentFocus();
        if (key == KeyEvent.KEYCODE_BUTTON_A || key == KeyEvent.KEYCODE_BUTTON_B || key == KeyEvent.KEYCODE_BUTTON_START) {
            if (e.getAction() == KeyEvent.ACTION_UP && e.getRepeatCount() == 0) {
                if (key == KeyEvent.KEYCODE_BUTTON_B) onBackPressed();
                else if (key == KeyEvent.KEYCODE_BUTTON_START) {
                    if (welcomeBegin != null) welcomeBegin.performClick();
                    else if (hero != null) hero.performClick();
                    else if (setupPlay != null && setupPlay.isEnabled()) setupPlay.performClick();
                } else if (focus != null && focus.isEnabled()) focus.performClick();
                else if (focus == null && welcomeBegin != null) welcomeBegin.performClick();
            }
            return true;
        }
        // a setting with values: left and right change it (B goes back to the commands)
        if ((key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) && focus instanceof Ff6Menu.Row) {
            SettingRow s = settingFor(focus);
            if (s != null && s.options != null) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) s.step(key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return true;
            }
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && pageHost != null && focus != null
                && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) && inside(pageHost, focus)) {
            View next = focus.focusSearch(key == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN);
            if (next == null || !inside(pageHost, next)) return true;      // the list's ends: stay on the page
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && pageHost != null && focus != null) {
            View side = pageHost.getVisibility() == View.VISIBLE ? pageHost : progress;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && inside(side, focus)) {
                View next = focus.focusSearch(View.FOCUS_LEFT);
                if (next == null || !inside(side, next)) {
                    Ff6Menu.Row row = job.status == PlayJob.Status.IDLE ? rowFor(page) : hero;
                    if (row != null && row.isFocusable()) row.requestFocus();
                    else hero.requestFocus();
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && !inside(side, focus)) {
                if (side == progress && progress.primary().requestFocus()) return true;
                if (side == pageHost && pageHost.requestFocus(View.FOCUS_DOWN)) return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        if (job.running()) {
            confirmStop();
            return;
        }
        if (job.status != PlayJob.Status.IDLE) {
            PlayJob.get().clear();
            focusHome();
            return;
        }
        if (loadingSave) return;
        if (welcome) super.onBackPressed();         // leaves the app; the welcome shows again next time
        else if (setupStep > GAME) goTo(setupStep - 1);
        else if (setupStep == GAME) goTo(HOME);
        else if (page == PAGE_CONTROLS) backToSettings();
        else if (pageHost != null && inside(pageHost, getCurrentFocus())) {
            Ff6Menu.Row row = rowFor(page);
            if (row != null) row.requestFocus();
        } else if (page != PAGE_PARTY) {
            Ff6Menu.Row row = rowFor(page);
            showPage(PAGE_PARTY, true);
            if (row != null) {
                row.requestFocus();
                choose(row);
            }
        } else super.onBackPressed();
    }

    // ---- the activity ---------------------------------------------------------------------------

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("highlighted_preset", highlightedPreset);
        state.putBoolean("welcome", welcome);
        state.putInt("page", page);
        state.putString("pending_access", pendingAccess);
        state.putString("pending_autoload", pendingAutoload);
        state.putString("autoload_next", autoloadNext);
        state.putStringArrayList("before_customize", beforeCustomize);
        super.onSaveInstanceState(state);
    }

    /** Moving to another screen or density: lay out again. A controller plugged in changes nothing. */
    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        int diff = config.diff(shownConfig);
        shownConfig = new Configuration(config);
        if ((diff & (ActivityInfo.CONFIG_SCREEN_SIZE | ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE
                | ActivityInfo.CONFIG_SCREEN_LAYOUT | ActivityInfo.CONFIG_DENSITY | ActivityInfo.CONFIG_UI_MODE)) != 0) {
            render();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(EXTRA_START_READY, false)) startReadyAsked = true;
        intent.removeExtra(EXTRA_START_READY);
        if (intent.getBooleanExtra("autoplay", false)) getIntent().putExtra("autoplay", true);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SETUP_MODS) {
            // backed out of Customize: the choices from before it, not the original game it started from
            if (res != RESULT_OK && beforeCustomize != null) ModsPrep.saveSelection(this, new LinkedHashSet<>(beforeCustomize));
            beforeCustomize = null;
            highlightedPreset = currentPreset();
            if (res == RESULT_OK) goTo(READY);      // customized: Play is the last step, on its own page
            else render();
            return;
        }
        if (res != RESULT_OK) return;
        if (req == REQ_MODS_AND_PLAY) {
            String autoload = autoloadNext;
            autoloadNext = null;
            if (!checkingGame && gamePath != null) play(autoload);
            else getIntent().putExtra("autoplay", true).putExtra(GameActivity.EXTRA_AUTOLOAD, autoload);
        } else if (req == REQ_GAME_TREE && data != null && data.getData() != null) {
            verifyPickedFolder(data.getData());
        }
    }

    /** Verify a candidate with the picker's grant before replacing the current game folder. */
    private void verifyPickedFolder(Uri uri) {
        int check = ++gameChecks;
        checkingGame = true;
        updateState();
        report("Checking the selected folder…", false);
        background(io, () -> {
            String path = null, summary = null;
            String failure = null;
            try {
                path = treeToPath(uri.toString());
                if (path == null) {
                    failure = "Choose the game folder in internal storage.";
                } else {
                    GameFiles.Result result = GameFiles.checkTree(getContentResolver(), uri);
                    if (!result.ok()) failure = result.advice();
                    else summary = "Game folder verified\n" + result.describe();
                }
            } catch (RuntimeException error) {
                failure = "Could not read that folder. Choose the 2015 Steam game folder.";
            }
            String rejected = failure, verifiedPath = path, verifiedSummary = summary;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || check != gameChecks) return;
                checkingGame = false;
                if (rejected != null) {
                    afterCheck = null;
                    updateState();
                    report(rejected, true);
                    return;
                }
                try {
                    getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException error) {
                    afterCheck = null;
                    updateState();
                    report("Could not keep access to that folder. Choose it again.", true);
                    return;
                }
                String old = prefs.getString("game_tree", null);
                prefs.edit().putString("game_tree", uri.toString()).apply();
                if (old != null && !old.equals(uri.toString())) {
                    try {
                        getContentResolver().releasePersistableUriPermission(Uri.parse(old), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (SecurityException ignored) {
                        // The previous grant is already gone.
                    }
                }
                report("", false);
                PlayJob.get().clear();
                applyGameCheck(verifiedPath, verifiedSummary, false, false);
            });
        });
    }

    @Override protected void onStart() {
        super.onStart();
        PlayJob.get().listen(this);
    }

    @Override protected void onStop() {
        PlayJob.get().unlisten(this);
        super.onStop();
    }

    /** A game's menu: the whole screen, the system bars a swipe away. */
    private void immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController bars = getWindow().getInsetsController();
            if (bars == null) return;
            bars.hide(android.view.WindowInsets.Type.systemBars());
            bars.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) {
            immersive();
            showAvailableUpdate();
        }
    }

    private void checkForUpdate() {
        if (updateCheckStarted || !prefs.getBoolean(CHECK_FOR_UPDATES, true)) return;
        updateCheckStarted = true;
        String installed = BuildInfo.versionName(this);
        background(updateIo, () -> {
            try {
                AppUpdate update = AppUpdate.latest(installed);
                if (update != null) ui.post(() -> {
                    availableUpdate = update;
                    showAvailableUpdate();
                });
            } catch (IOException | JSONException unavailable) {
                Log.d(BuildInfo.LOG_TAG, "Could not check for an app update: " + unavailable.getMessage());
            }
        });
    }

    private void showAvailableUpdate() {
        if (availableUpdate == null || !resumed || !hasWindowFocus() || busy()
                || isFinishing() || isDestroyed() || !prefs.getBoolean(CHECK_FOR_UPDATES, true)) return;
        AppUpdate update = availableUpdate;
        availableUpdate = null;
        showDialog(Ff6Menu.dialog(this).setTitle("Update available")
                .setMessage("AtmaRecomp " + update.tag() + " is available on GitHub.\nInstalled version: "
                        + BuildInfo.versionName(this))
                .setNegativeButton("Later", null)
                .setPositiveButton("View release", (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(update.releaseUrl())));
                    } catch (ActivityNotFoundException unavailable) {
                        showDialog(Ff6Menu.dialog(this).setTitle("Open this release in a browser")
                                .setMessage(update.releaseUrl()).setPositiveButton(android.R.string.ok, null));
                    }
                }));
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        immersive();
        PlayJob.get().launcherVisible(true);
        getSystemService(NotificationManager.class).cancel(DONE_NOTIFICATION);
        refreshMods();
        // what the player changed in the game's own settings (GameMenu) is the launcher's now too
        if (GameSettings.takeFromGame(this, prefs)) refreshSettings();
        if (notifyValue != null) notifyValue.setText(notificationsOn() ? "On" : "Off");
        refreshSteamAccount();
        boolean access = canAccessGame();
        if (access != hadAccess) {                  // read without access, the names and art were empty
            hadAccess = access;
            names = null;
            art = null;
            latestRead = false;
        }
        updateState();                              // "All files access" may have changed meanwhile
        if (!checkingGame && SystemClock.elapsedRealtime() - lastGameCheck > RECHECK_GAME_MS) refreshGame(true);
        else if (setupStep == HOME) refreshParty();     // back from Mods: Play's line on any page
        applyWallpaper();
        resumePending();
        // woken after a Screen off build: the ready launcher, not the black cover
        if (darkScreen != null && job.status == PlayJob.Status.READY) darkScreen.dismiss();
        startReady(startReadyAsked);
        startReadyAsked = false;
        buildMode();                                // back during a build that has not been asked yet
        checkForUpdate();
        showAvailableUpdate();
    }

    @Override
    protected void onPause() {
        resumed = false;
        PlayJob.get().launcherVisible(false);
        super.onPause();
    }

    // ---- Play -----------------------------------------------------------------------------------

    @Override
    public void changed(PlayJob.State s) {
        PlayJob.State before = job;
        job = s;
        if (s.status == PlayJob.Status.IDLE) {
            String note = PlayJob.get().takeNote();
            if (note != null) report(note, false);
        }
        if (s.status == PlayJob.Status.READY && setupStep != HOME && setupDone()) {
            setupStep = HOME;                       // Play ended the setup
            highlightedPreset = null;
            render();
        } else {
            updateState();
        }
        if (s.status != before.status) {
            if (s.status == PlayJob.Status.READY) {
                art = null;                         // a new profile: the portraits may change
                latestRead = false;
                startReady(false);
            }
            if (s.status != PlayJob.Status.IDLE || before.running()) focusHome();
            if (s.status == PlayJob.Status.IDLE && setupStep == HOME) refreshParty();
        }
        buildMode();
        showAvailableUpdate();
    }

    /**
     * A build that compiles asks once whether to keep the screen on or let it sleep.
     * A Screen off build ends without lighting the screen or starting the game: the black cover
     * stays until a tap, and the game waits for Start (startReady).
     */
    private void buildMode() {
        boolean building = job.running() && job.stage == PlayJob.BUILD;
        Boolean fast = PlayJob.get().fastBuild();
        if (building && Boolean.TRUE.equals(fast)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (!building) {
            if (darkScreen != null && !job.running() && job.status != PlayJob.Status.READY) darkScreen.dismiss();
            if (buildDialog != null && buildDialog.isShowing()) buildDialog.dismiss();
            return;
        }
        if (job.compiling && fast == null && resumed && !isFinishing() && (buildDialog == null || !buildDialog.isShowing())) {
            buildDialog = Ff6Menu.show(Ff6Menu.dialog(this).setTitle("How should the game build?")
                    .setMessage("Fast adjusts the build to this device's CPU and memory and keeps the screen on."
                            + "\n\nScreen off limits the background workload and lets the display sleep. "
                            + "Press Start when you return.")
                    .setPositiveButton("Fast", (d, w) -> PlayJob.get().chooseBuild(this, true))
                    .setNegativeButton("Screen off", (d, w) -> {
                        PlayJob.get().chooseBuild(this, false);
                        darkScreen();
                    })
                    .setCancelable(false));
        }
    }

    /** Screen off: black (an OLED's pixels off) at the lowest brightness, until the system's
     *  timeout turns the screen off. A tap or Back shows the progress again. */
    private void darkScreen() {
        if (darkScreen != null || isFinishing()) return;
        android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        View black = new View(this);
        black.setBackgroundColor(0xFF000000);
        black.setContentDescription("Screen off while the game builds. Tap to see the progress.");
        black.setOnClickListener(v -> d.dismiss());
        d.setContentView(black);
        d.setOnDismissListener(x -> {
            if (darkScreen == d) darkScreen = null;
        });
        if (d.getWindow() != null) {
            WindowManager.LayoutParams lp = d.getWindow().getAttributes();
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF;
            d.getWindow().setAttributes(lp);
        }
        darkScreen = d;
        d.show();
    }

    /** "/storage/emulated/0/..." for a folder picked in internal storage, or null (SD cards: not yet). */
    static String treeToPath(String tree) {
        if (tree == null) return null;
        String doc = DocumentsContract.getTreeDocumentId(Uri.parse(tree));
        if (!doc.startsWith("primary:")) return null;
        return Environment.getExternalStorageDirectory().getAbsolutePath() + "/" + doc.substring(8);
    }

    /** Play: get the selected mods ready, build the game when needed, then start it. autoload:
     *  pick that save at the title (SaveStates.autoload). */
    private void play(String autoload) {
        if (busy() || afterGameCheck(() -> play(autoload))) return;
        if (gamePath == null) {
            report(gameMessage, true);
            return;
        }
        if (!canAccessGame()) {
            askAccess("play", autoload);
            return;
        }
        Set<String> selected = ModsPrep.loadSelection(this);
        if (setupStep == HOME && missingMods(selected) > 0) {
            autoloadNext = autoload;
            openMods(true, false);
            return;
        }
        report("", false);
        if (!PlayJob.get().start(this, new PlayJob.Request(gamePath, selected, autoload, setupStep != HOME))) {
            report("Could not start preparing the game. Try again with the launcher open.", true);
            return;
        }
        askNotifications();
    }

    /** Starts the ready game: when asked (the Start button or the notification), or by itself
     *  when the launcher is on screen soon after the game got ready, unless it built with the
     *  screen off (nobody may be there to play). */
    private void startReady(boolean asked) {
        if (job.status != PlayJob.Status.READY || !resumed || steam.busy()) return;
        if (!getSystemService(PowerManager.class).isInteractive()) return;
        if (!asked && (SystemClock.elapsedRealtime() - job.finished > READY_AUTOSTART_MS
                || Boolean.FALSE.equals(PlayJob.get().fastBuild()))) return;
        Intent game = PlayJob.get().takeLaunch();
        if (game == null) return;
        File achievements = steam.achievementFolder();
        if (achievements != null) game.putExtra(GameActivity.EXTRA_STEAM_ACHIEVEMENTS, achievements.getAbsolutePath());
        String profile = game.getStringExtra(GameActivity.EXTRA_MODS_PROFILE);
        report(profile == null || profile.isEmpty() ? "Starting the original game…" : "Starting with your mods…", false);
        Runnable go = () -> {
            try {
                startActivity(game);
            } catch (RuntimeException error) {
                report("Could not start the game. " + PlayJob.describe(error), true);
            }
        };
        if (endStaleGame()) ui.postDelayed(go, 700);
        else go.run();
    }

    /** The game's process still alive with the launcher in front (its window already closed):
     *  ended, so the new game does not start inside it. */
    private boolean endStaleGame() {
        List<ActivityManager.RunningAppProcessInfo> processes = getSystemService(ActivityManager.class).getRunningAppProcesses();
        if (processes == null) return false;
        boolean ended = false;
        for (ActivityManager.RunningAppProcessInfo p : processes) {
            if ((getPackageName() + ":game").equals(p.processName)) {
                android.os.Process.killProcess(p.pid);
                ended = true;
            }
        }
        return ended;
    }

    private boolean canAccessGame() {
        if (gamePath == null) return false;
        if (Environment.isExternalStorageManager()) return true;
        File own = getExternalFilesDir(null);
        return own != null && gamePath.startsWith(own.getAbsolutePath() + File.separator);
    }

    /** "All files access", explained first; what was asked carries on when the player comes back. */
    private void askAccess(String what, String autoload) {
        showDialog(Ff6Menu.dialog(this).setTitle("Allow access to the game folder")
                .setMessage("The game reads its files straight from " + gamePath + ". On the next screen, turn on "
                        + "\"All files access\" for AtmaRecomp, then come back: "
                        + ("play".equals(what) ? "Play carries on." : "setup".equals(what) ? "setup carries on."
                        : "the save loads."))
                .setPositiveButton("Open settings", (d, w) -> openAccessSettings(what, autoload))
                .setNegativeButton(android.R.string.cancel, null));
    }

    /** The system's "All files access" page for this app; what was asked carries on on return. */
    private void openAccessSettings(String what, String autoload) {
        pendingAccess = what;
        pendingAutoload = autoload;
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException error) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (ActivityNotFoundException none) {
                pendingAccess = null;
                report("This device has no \"All files access\" setting.", true);
            }
        }
    }

    /** Back from the access settings: carry on with what was asked (once the folder is checked). */
    private void resumePending() {
        if (pendingAccess == null || checkingGame) return;
        String what = pendingAccess, autoload = pendingAutoload;
        pendingAccess = pendingAutoload = null;
        if (!canAccessGame()) {
            report("AtmaRecomp still cannot read " + (gamePath == null ? "the game folder" : gamePath)
                    + ". Allow \"All files access\" to play from there.", true);
            return;
        }
        if ("play".equals(what)) {
            play(autoload);
            return;
        }
        if ("setup".equals(what)) {
            if (setupStep == GAME && !busy()) goTo(PRESET);
            return;
        }
        String game = gamePath;
        background(io, () -> {
            SaveStates.Save found = null;
            try {
                List<SaveStates.Save> all = new ArrayList<>(SaveStates.kept(this));
                all.addAll(SaveStates.gameSaves(game));
                SaveStates.Save auto = SaveStates.autosave(this);
                if (auto != null) all.add(auto);
                for (SaveStates.Save s : all) {
                    if (what.startsWith("file:") ? s.file != null && what.substring(5).equals(s.file.getAbsolutePath())
                            : s.file == null && what.equals("slot:" + s.slot)) found = s;
                }
            } catch (RuntimeException ignored) {
                // reported below
            }
            SaveStates.Save save = found;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (save == null || save.empty) report("That save is gone. Choose another in Save States.", true);
                else loadAndPlay(save);
            });
        });
    }

    private void openMods(boolean play, boolean downloaded) {
        Intent intent = new Intent(this, ModsActivity.class).putExtra(ModsActivity.EXTRA_PLAY, play)
                .putExtra(ModsActivity.EXTRA_DOWNLOADED, downloaded);
        if (canAccessGame()) intent.putExtra(ModsActivity.EXTRA_GAME, gamePath);
        if (play) startActivityForResult(intent, REQ_MODS_AND_PLAY);
        else startActivity(intent);
    }

    /** Checks the game folder off the UI thread. quiet: keep showing the last result meanwhile
     *  (the check on return to the launcher). */
    private void refreshGame(boolean quiet) {
        int check = ++gameChecks;
        checkingGame = true;
        if (!quiet) {
            gamePath = null;
            gameMessage = "Checking the game folder…";
            invalidGame = false;
            showGameStatus();
            updateState();
        }
        background(io, () -> {
            File dev = new File(getExternalFilesDir(null), "game");
            String tree = prefs.getString("game_tree", null);
            String path = null, message = "No game folder selected.";
            boolean badFolder = false;
            try {
                GameFiles.Result verified = null;
                if (tree != null) {
                    verified = GameFiles.checkTree(getContentResolver(), Uri.parse(tree));
                    path = treeToPath(tree);
                } else if (new File(dev, "FF6.exe").isFile()) {
                    verified = GameFiles.checkDir(dev);
                    path = dev.getAbsolutePath();
                }
                if (verified != null) {
                    if (!verified.ok()) {
                        message = verified.advice();
                        path = null;
                    } else if (path == null) {
                        message = "Choose the game folder in internal storage.";
                    } else {
                        message = "Game folder verified\n" + verified.describe();
                    }
                    badFolder = path == null;
                }
            } catch (RuntimeException error) {
                message = "Could not read that folder (it may have been moved, or access was removed). "
                        + "Choose the Steam game folder again.";
                path = null;
                badFolder = true;
            }
            String checkedPath = path, checkedMessage = message;
            boolean invalid = badFolder;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || check != gameChecks) return;
                applyGameCheck(checkedPath, checkedMessage, invalid, quiet);
            });
        });
    }

    private void applyGameCheck(String path, String message, boolean invalid, boolean quiet) {
        boolean changed = !Objects.equals(gamePath, path) || invalidGame != invalid;
        checkingGame = false;
        lastGameCheck = SystemClock.elapsedRealtime();
        if (changed) {
            names = null;
            if (art != null) art.close();
            art = null;
            latest = null;
            latestRead = false;
        }
        gamePath = path;
        gameMessage = message;
        invalidGame = invalid;
        hadAccess = canAccessGame();
        showGameStatus();
        updateState();
        applyWallpaper();
        boolean shown = setupStep == HOME && pageHost != null && (changed || !quiet)
                && (page == PAGE_PARTY || page == PAGE_STATES || page == PAGE_FILES);
        if (shown) showPage(page, false);
        // Play's line (the last save, the mods) whatever page shows: the Party page reads it itself
        if (setupStep == HOME && !(shown && page == PAGE_PARTY)) refreshParty();
        resumePending();
        Runnable pressed = afterCheck;
        afterCheck = null;
        if (pressed != null) {
            report("", false);                      // afterGameCheck's "Checking the game folder…"
            pressed.run();
        }
        // Developer shortcut: `am start -n <package>/com.ff6recomp.MainActivity --ez autoplay true`
        if (getIntent().getBooleanExtra("autoplay", false)) {
            getIntent().removeExtra("autoplay");
            String autoload = getIntent().getStringExtra(GameActivity.EXTRA_AUTOLOAD);
            getIntent().removeExtra(GameActivity.EXTRA_AUTOLOAD);
            play(autoload);
        }
    }

    private void showGameStatus() {
        if (gameStatus != null) {
            boolean setup = setupStep != HOME, verified = setup && gamePath != null && !checkingGame;
            gameStatus.setText(verified ? "✓  " + gameMessage : gameMessage);
            gameStatus.setTextColor(invalidGame ? Ff6Menu.ERROR : verified ? Ff6Menu.HP : setup ? Ff6Menu.LABEL : Ff6Menu.TEXT);
        }
    }

    private void refreshMods() {
        if (modsStatus == null) return;
        Set<String> selected = ModsPrep.loadSelection(this);
        if (!selected.isEmpty()) {
            int missing = missingMods(selected);
            modsStatus.setText(selected.size() + (selected.size() == 1 ? " file" : " files") + " chosen  ·  "
                    + (missing == 0 ? "all downloaded" : missing + " to download first"));
        } else {
            modsStatus.setText("None chosen: the original game, as it shipped.");
        }
    }

    private int missingMods(Set<String> selection) {
        int missing = 0;
        for (String file : selection) if (ModsPrep.local(this, file) == null) missing++;
        return missing;
    }

    // ---- small view helpers (PresetPicker uses these too) --------------------------------------

    TextView text(String s, int sp, int color) {
        TextView t = Ff6Menu.text(this, s, sp, color, false);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    Button button(String s) {
        return Ff6Menu.button(this, s, null);
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        steam.close();
        if (dialog != null) dialog.dismiss();
        if (buildDialog != null) buildDialog.dismiss();
        if (darkScreen != null) darkScreen.dismiss();
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        updateIo.shutdownNow();
        work.shutdown();                 // a save being loaded or an import finishes its write
        if (art != null) art.close();
        super.onDestroy();
    }
}
