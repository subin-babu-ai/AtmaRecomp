package com.ff6recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The companion display:
 * a header (where, play time, gil, the journal book), a row of tabs, the party on the left
 * (hideable with «) beside the tab's panel, and the command deck: Menu, Save, Load, Speed, Battles, Auto.
 *
 * Tabs: Overview (the touch battle menu in combat; the map on the
 * world map; items in fields: tap one, then who gets it, and the game uses it), Party (a member's
 * stats, gear and esper), Map (the route walked this session), Items, Key items and Extras (the
 * boosters and the collections the game keeps: espers, Bushido, Blitzes, Lores, Rages, Dances) and
 * Guide (the ffvi-perfect-run.web.app 100% checklist, zone by zone, from GuideData).
 *
 * The game thread writes a JSON snapshot ten times a second (src/host/ff6_companion.c); this view
 * polls it on the UI thread and redraws when it changes. It shares the launcher's navy panels,
 * gold frames and serif headings. Portraits come from the
 * player's own game files (CompanionArt).
 */
final class CompanionView extends View {
    interface SnapshotSource {
        /** The latest snapshot (UTF-8 JSON), or null before the game core runs. */
        byte[] state();
    }

    /** What the panel's buttons do in the game (GameActivity). */
    interface Commands {
        void menu();
        void save(java.util.function.Consumer<String> note);
        void load(java.util.function.Consumer<String> note);
        /** FF6_PANEL_* setting or toggle (src/hle/ff6_hle.h). */
        void set(int what, int value);
        /** The touch battle menu (FF6_BATTLE_*, src/host/ff6_battle_menu.c); returns its request. */
        int battle(int op, int arg);
    }

    // FF6_BATTLE_* requests and the SDL controller buttons the pad row presses
    private static final int BM_PAD = 1, BM_COMMAND = 2, BM_ITEM = 3, BM_TARGET = 5, BM_FIELD_ITEM = 6;
    private static final int PAD_A = 0, PAD_B = 1;
    private static final int MODE_COMMANDS = 3, MODE_LIST = 1, MODE_TARGETS = 5, CMD_ITEMS = 1;

    private static final String[] NAMES = {"Terra", "Locke", "Cyan", "Shadow", "Edgar", "Sabin", "Celes",
            "Strago", "Relm", "Setzer", "Mog", "Gau", "Gogo", "Umaro"};
    private static final String[] SLOTS = {"Right hand", "Left hand", "Head", "Body", "Relic 1", "Relic 2"};
    private static final String[] STATS = {"Vigor", "Speed", "Stamina", "Magic"};

    static final int TAB_AUTO = 0, TAB_PARTY = 1, TAB_MAP = 2, TAB_ITEMS = 3, TAB_KEYS = 4, TAB_EXTRAS = 5,
            TAB_GUIDE = 6, SHOW_JOURNAL = 7, SHOW_FOES = 8, SHOW_BATTLE = 9;
    private static final String[] TABS = {"Overview", "Party", "Map", "Items", "Key items", "Extras", "Guide"};
    private static final int CMD_MENU = 0, CMD_SAVE = 1, CMD_LOAD = 2, CMD_SPEED = 3, CMD_BATTLES = 4,
            CMD_AUTO = 5;
    private static final String[] DECK = {"Menu", "Save", "Load", "Battle speed", "Battles", "Auto"};
    private static final int SET_SPEED = 1, SET_ENCOUNTERS = 2, SET_AUTO = 5, SET_SOUND = 6;
    /** Random battles in percent of the game's own (FF6_PANEL_ENCOUNTERS), as Extras lists them. */
    private static final int[] RATES = {0, 50, 100, 200};
    private static final String[] RATE_NAMES = {"None", "Half", "Normal", "Double"};
    /** The game's menu select sound (the native side plays 0x152, its item-used sound, after a use). */
    private static final int SOUND_SELECT = 0x164;

    private static final int WIN_TOP = Ff6Menu.WIN_TOP, WIN_BOTTOM = Ff6Menu.WIN_BOTTOM,
            FRAME = Ff6Menu.FRAME, FRAME_DARK = Ff6Menu.FRAME_DARK, LABEL = Ff6Menu.LABEL,
            TEXT = Ff6Menu.TEXT, DIM = 0xFFB1B9D5, GOLD = Ff6Menu.GOLD,
            GOLD_A = 0xFFEACB6E, GOLD_B = 0xFFB98E2E, GOLD_INK = 0xFF2B1D02,
            HP_BAR = Ff6Menu.HP, HP_LOW = 0xFFFFB347, HP_CRIT = Ff6Menu.ERROR, MP_BAR = Ff6Menu.MP,
            BAR_BACK = Ff6Menu.BACKDROP, PRESSED = 0xE82C3C8C, ROW_LINE = 0xFF344263;

    private final SnapshotSource snapshots;
    private final Session session;
    private final Commands commands;
    private final SharedPreferences prefs;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Typeface regular = Ff6Menu.SANS, bold = Ff6Menu.SANS_BOLD, title = Ff6Menu.SERIF;
    private final List<Hit> hits = new ArrayList<>();
    private final ScaleGestureDetector pinch;
    private final int touchSlop;
    private final RectF mapRect = new RectF(), listRect = new RectF();
    private String last = "";
    private JSONObject state = new JSONObject();
    private int map = -1, tileX, tileY, facing, inspectedMap = -1;
    private float centerX, centerY, zoom = 1, scroll, contentH, unit = 1;
    private float downX, downY, lastX, lastY;
    private boolean follow = true, mapGesture, listGesture, dragged, partyHidden;
    private Hit pressed;
    private String note;
    private long noteUntil;
    private int scrolledView = -1;
    private int battleRequest, battleDone;
    private int pickItem = -1;                    // the field item waiting for who gets it
    private List<GuideRow> guideRows;            // the open zone's rows, built once per zone
    private int guideRowsZone = -1;

    static final class Session {
        final Map<Integer, Route> routes = new LinkedHashMap<>();
        volatile CompanionData data = new CompanionData();
        CompanionArt art;
        int tab = TAB_AUTO, member = -1;
        volatile GuideData guide;
        int guideZone = -1;                      // the Guide tab's open zone, -1 for the zone list
        float guideListScroll;
        int guideMap = -1;                       // the map the Guide last matched a zone for
        String world;                            // "WoB" or "WoR", from the last world map seen
        private boolean loading;

        void load(String gameDir, String profile) {
            if (loading) return;
            loading = true;
            art = new CompanionArt(gameDir, profile);
            new Thread(() -> data = CompanionData.load(gameDir), "FF6 companion data").start();
        }
    }

    private static final class Route {
        final BitSet tiles = new BitSet(256 * 256);
        int x, y;

        void visit(int x, int y) {
            tiles.set(y * 256 + x);
            this.x = x;
            this.y = y;
        }
    }

    private static final class Hit {
        final RectF rect;
        final Runnable run;
        final boolean feedback;

        Hit(RectF rect, Runnable run, boolean feedback) {
            this.rect = rect;
            this.run = run;
            this.feedback = feedback;
        }
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refresh();
            postDelayed(this, 100);
        }
    };

    CompanionView(Context c, SnapshotSource snapshots, Session session, Commands commands) {
        super(c);
        this.snapshots = snapshots;
        this.session = session;
        this.commands = commands;
        prefs = c.getSharedPreferences("ff6companion", Context.MODE_PRIVATE);
        partyHidden = prefs.getBoolean("party_hidden", false);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                changeZoom(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        setBackgroundColor(Color.BLACK);
        if (session.guide == null) {
            Context app = c.getApplicationContext();
            new Thread(() -> session.guide = GuideData.load(app), "FF6 guide").start();
        }
    }

    void start() {
        removeCallbacks(poll);
        post(poll);
    }

    void stop() {
        removeCallbacks(poll);
    }

    /** Developer aid, in debuggable builds only: files/companion.tap ("x y") taps the panel there,
     *  and files/companion.shot makes it draw itself into files/companion.png with its snapshot in
     *  companion.json for diagnostics when the display is off. */
    private void selfShot() {
        if ((getContext().getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        java.io.File dir = getContext().getExternalFilesDir(null);
        java.io.File tap = dir == null ? null : new java.io.File(dir, "companion.tap");
        if (tap != null && tap.isFile()) {                  // "x y": a tap there (adb cannot reach this panel while its screen is off)
            try {
                String[] xy = new String(java.nio.file.Files.readAllBytes(tap.toPath()), StandardCharsets.US_ASCII).trim().split("\\s+");
                float x = Float.parseFloat(xy[0]), y = Float.parseFloat(xy[1]);
                long t = SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
                MotionEvent up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0);
                onTouchEvent(down);
                onTouchEvent(up);
                down.recycle();
                up.recycle();
            } catch (java.io.IOException | RuntimeException ignored) {
                // a developer aid only
            }
            tap.delete();
        }
        java.io.File request = dir == null ? null : new java.io.File(dir, "companion.shot");
        if (request == null || !request.delete() || getWidth() == 0) return;
        Bitmap b = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
        draw(new Canvas(b));
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, "companion.png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            java.nio.file.Files.write(new java.io.File(dir, "companion.json").toPath(), last.getBytes(StandardCharsets.UTF_8));
        } catch (java.io.IOException ignored) {
            // a developer aid only
        }
        b.recycle();
    }

    private void refresh() {
        selfShot();
        boolean noteShown = note != null;
        if (noteShown && SystemClock.uptimeMillis() > noteUntil) {
            note = null;
            invalidate();
        }
        byte[] b = snapshots.state();
        if (b == null) return;
        String s = new String(b, StandardCharsets.UTF_8);
        if (s.equals(last)) return;
        last = s;
        try {
            state = new JSONObject(s);
        } catch (org.json.JSONException e) {
            state = new JSONObject();
        }
        int done = state.optInt("bmDone");
        if (done != battleDone) {                   // a battle menu request finished
            battleDone = done;
            String result = state.optString("bmNote");
            if (done == battleRequest && !result.isEmpty()) note(result);
        }
        updateRoute();
        int at = state.optInt("map", -1);
        if (at == 0 || at == 1) session.world = at == 0 ? "WoB" : "WoR";
        invalidate();
    }

    private void updateRoute() {
        if (!ready() || battle()) return;
        int x = state.optInt("x", -1), y = state.optInt("y", -1);
        if (x < 0 || y < 0 || x > 255 || y > 255) return;
        int next = state.optInt("map");
        if (next != map) {
            map = next;
            inspectedMap = -1;
            follow = true;
        }
        tileX = x;
        tileY = y;
        facing = state.optInt("dir");
        Route route = session.routes.computeIfAbsent(map, ignored -> new Route());
        if (!route.tiles.isEmpty() && Math.abs(route.x - x) + Math.abs(route.y - y) <= 4) {
            int fromX = route.x, fromY = route.y;
            if (fromX == x) {
                for (int i = Math.min(fromY, y); i < Math.max(fromY, y); i++) route.visit(x, i);
            } else if (fromY == y) {
                for (int i = Math.min(fromX, x); i < Math.max(fromX, x); i++) route.visit(i, y);
            }
        }
        route.visit(x, y);
        if (follow) {
            centerX = x;
            centerY = y;
        }
    }

    private boolean ready() {
        return state.optInt("ready") == 1;
    }

    private boolean battle() {
        return "battle".equals(state.optString("mode"));
    }

    private JSONArray chars() {
        JSONArray a = state.optJSONArray("chars");
        return a == null ? new JSONArray() : a;
    }

    void note(String message) {
        note = message;
        noteUntil = SystemClock.uptimeMillis() + 2200;
        invalidate();
    }

    // ---- drawing ------------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), u = Math.min(w, h) / 1080f, pad = 14 * u, gap = 12 * u;
        unit = u;
        hits.clear();
        mapRect.setEmpty();
        listRect.setEmpty();
        c.drawColor(Ff6Menu.BACKDROP);
        if (!ready()) {
            label(c, "Companion", w / 2, h / 2 - 18 * u, 46 * u, GOLD, Paint.Align.CENTER, title);
            label(c, "Start or load a game to see your party.", w / 2, h / 2 + 35 * u,
                    26 * u, DIM, Paint.Align.CENTER, regular);
            return;
        }
        boolean battle = battle();

        // header: where, play time, gil, the journal book
        RectF head = new RectF(pad, pad, w - pad, pad + 96 * u);
        window(c, head, u, false);
        RectF journal = new RectF(head.right - 116 * u, head.top + 10 * u, head.right - 10 * u, head.bottom - 10 * u);
        deckButton(c, journal, session.tab == SHOW_JOURNAL, pressedOn(journal), u);
        RectF book = new RectF(journal.centerX() - 20 * u, journal.top + 8 * u,
                journal.centerX() + 20 * u, journal.top + 42 * u);
        drawBook(c, book, pressedOn(journal), u);
        label(c, "Journal", journal.centerX(), journal.bottom - 10 * u, 20 * u, TEXT, Paint.Align.CENTER, bold);
        hits.add(new Hit(journal, () -> show(SHOW_JOURNAL), true));
        String gil = String.format(Locale.US, "%,d G", state.optLong("gil"));
        long t = state.optLong("time");
        String time = String.format(Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60);
        float right = journal.left - 20 * u;
        text.setTypeface(regular);
        text.setTextSize(32 * u);
        float gilW = Math.max(text.measureText(gil), 120 * u);
        label(c, "Gil", right - gilW, head.top + 36 * u, 22 * u, LABEL, Paint.Align.LEFT, regular);
        label(c, gil, right - gilW, head.top + 76 * u, 32 * u, GOLD, Paint.Align.LEFT, regular);
        float tx = right - gilW - 40 * u - Math.max(text.measureText(time), 130 * u);
        label(c, "Time", tx, head.top + 36 * u, 22 * u, LABEL, Paint.Align.LEFT, regular);
        label(c, time, tx, head.top + 76 * u, 32 * u, TEXT, Paint.Align.LEFT, regular);
        String where = battle ? "Battle" : session.data.place(state.optInt("map"));
        float whereWidth = tx - head.left - 42 * u;
        label(c, ellipsize(where, whereWidth, 38 * u, title), head.left + 22 * u, head.centerY() + 13 * u,
                38 * u, GOLD, Paint.Align.LEFT, title);

        // tabs and the party's «
        float tabTop = head.bottom + gap, tabH = 64 * u, hideW = 70 * u;
        float tw = (w - 2 * pad - hideW - TABS.length * 8 * u) / TABS.length;
        for (int i = 0; i < TABS.length; i++) {
            int tab = i;
            RectF r = new RectF(pad + i * (tw + 8 * u), tabTop, pad + i * (tw + 8 * u) + tw, tabTop + tabH);
            boolean sel = session.tab == i;
            tabShape(c, r, sel, pressedOn(r), u);
            String name = i == TAB_AUTO && battle ? "Battle" : TABS[i];
            label(c, name, r.centerX(), r.centerY() + 10 * u, fit(name, r.width() - 14 * u, 27 * u, sel ? bold : regular),
                    sel ? GOLD_INK : TEXT, Paint.Align.CENTER, sel ? bold : regular);
            hits.add(new Hit(r, () -> show(tab), true));
        }
        RectF hide = new RectF(w - pad - hideW, tabTop, w - pad, tabTop + tabH);
        tabShape(c, hide, false, pressedOn(hide), u);
        label(c, partyHidden ? "»" : "«", hide.centerX(), hide.centerY() + 12 * u, 36 * u, TEXT, Paint.Align.CENTER, bold);
        hits.add(new Hit(hide, () -> {
            partyHidden = !partyHidden;
            prefs.edit().putBoolean("party_hidden", partyHidden).apply();
            invalidate();
        }, true));

        // the deck
        float deckH = 104 * u, deckTop = h - pad - deckH;
        float bw = (w - 2 * pad - (DECK.length - 1) * 10 * u) / DECK.length;
        for (int i = 0; i < DECK.length; i++) {
            int cmd = i;
            RectF r = new RectF(pad + i * (bw + 10 * u), deckTop, pad + i * (bw + 10 * u) + bw, deckTop + deckH);
            boolean on = isOn(cmd);
            deckButton(c, r, on, pressedOn(r), u);
            String l = DECK[i];
            if (cmd == CMD_SPEED && on) l = "Battle " + (autoOn() ? 4 : battleSpeed()) + "×";
            else if (cmd == CMD_BATTLES && on) l = encounters() == 0 ? "No battles" : encounters() == 50 ? "Battles ½" : "Battles 2×";
            else if (cmd == CMD_AUTO) l = on ? "Auto: On" : "Auto: Off";
            deckIcon(c, cmd, r.centerX(), r.top + 38 * u, on ? GOLD : TEXT, u);
            label(c, l, r.centerX(), r.bottom - 20 * u, fit(l, r.width() - 16 * u, 26 * u, bold), on ? GOLD : TEXT,
                    Paint.Align.CENTER, bold);
            hits.add(new Hit(r, () -> command(cmd), true));
        }

        // body: the party column and the panel
        float top = tabTop + tabH + gap, bottom = deckTop - gap;
        float colW = partyHidden ? 0 : Math.min(410 * u, (w - 2 * pad - gap) * 0.36f);
        if (!partyHidden) drawPartyColumn(c, new RectF(pad, top, pad + colW, bottom), u);
        RectF panel = new RectF(pad + (partyHidden ? 0 : colW + gap), top, w - pad, bottom);
        window(c, panel, u, false);
        int view = session.tab;
        if (view == TAB_AUTO) view = battle ? SHOW_BATTLE : "world".equals(state.optString("mode")) ? TAB_MAP : TAB_ITEMS;
        if (view != scrolledView) {
            scrolledView = view;
            scroll = 0;
        }
        RectF in = new RectF(panel.left + 20 * u, panel.top + 16 * u, panel.right - 20 * u, panel.bottom - 16 * u);
        c.save();
        c.clipRect(panel.left + 4 * u, panel.top + 4 * u, panel.right - 4 * u, panel.bottom - 4 * u);
        contentH = 0;
        switch (view) {
            case SHOW_FOES: drawFoes(c, in, u); break;
            case SHOW_BATTLE: drawBattle(c, in, u); break;
            case TAB_PARTY: drawParty(c, in, u); break;
            case TAB_MAP: drawMap(c, in, u); break;
            case TAB_ITEMS: drawItems(c, in, u); break;
            case TAB_KEYS: drawKeys(c, in, u); break;
            case TAB_EXTRAS: drawExtras(c, in, u); break;
            case SHOW_JOURNAL: drawJournal(c, in, u); break;
            case TAB_GUIDE: drawGuide(c, in, u); break;
        }
        c.restore();
        if (pickItem >= 0) {
            if (battle) pickItem = -1;
            else drawItemTarget(c, panel, u);
        }
        if (!listRect.isEmpty()) {
            float max = Math.max(0, contentH - listRect.height());
            scroll = Math.min(scroll, max);
            if (max > 0) {                       // a thin scroll bar
                float th = Math.max(40 * u, listRect.height() * listRect.height() / contentH);
                float ty = listRect.top + (listRect.height() - th) * (scroll / max);
                paint.setShader(null);
                paint.setColor(0x60C7CFE3);
                c.drawRoundRect(panel.right - 12 * u, ty, panel.right - 7 * u, ty + th, 3 * u, 3 * u, paint);
            }
        }
        if (note != null) {
            text.setTypeface(bold);
            text.setTextSize(28 * u);
            float nw = text.measureText(note) + 48 * u;
            RectF r = new RectF(panel.centerX() - nw / 2, panel.bottom - 76 * u, panel.centerX() + nw / 2, panel.bottom - 20 * u);
            paint.setShader(null);
            paint.setColor(0xE0101830);
            c.drawRoundRect(r, 14 * u, 14 * u, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * u);
            paint.setColor(GOLD);
            c.drawRoundRect(r, 14 * u, 14 * u, paint);
            paint.setStyle(Paint.Style.FILL);
            label(c, note, r.centerX(), r.centerY() + 10 * u, 28 * u, GOLD, Paint.Align.CENTER, bold);
        }
    }

    private boolean pressedOn(RectF r) {
        return pressed != null && pressed.rect.equals(r);
    }

    private void show(int view) {
        if (view == TAB_GUIDE) session.guideMap = -1;   // open where the party is
        if (session.tab != view) {
            session.tab = view;
            scroll = 0;
        }
        invalidate();
    }

    /** The battle speed the player chose, 1× to 4× (Auto plays at 4× whatever it is). */
    private int battleSpeed() {
        return Math.max(1, Math.min(4, state.optInt("battleSpeed", 1)));
    }

    /** While Auto is on, battles play at 4× and the chosen speed waits for Auto to go off. */
    private void speedNote(int speed) {
        if (autoOn()) note((speed == 1 ? "Normal speed" : speed + "×") + " once Auto is off");
        else note(speed == 1 ? "Normal battle speed" : speed + "× during battles");
    }

    private boolean autoOn() {
        return state.optInt("auto") == 1;
    }

    /** The speed button is lit while battles run faster: a chosen speed above 1×, or Auto (4×). */
    private boolean isOn(int cmd) {
        if (cmd == CMD_SPEED) return autoOn() || battleSpeed() > 1;
        if (cmd == CMD_BATTLES) return encounters() != 100;
        if (cmd == CMD_AUTO) return autoOn();
        return false;
    }

    private int encounters() {
        return state.optInt("encounters", 100);
    }

    /** For this session; the launcher's Random battles setting is the rate each game starts with. */
    private void setEncounters(int rate) {
        if (rate == encounters()) return;
        commands.set(SET_ENCOUNTERS, rate);
        note(rate == 0 ? "No random battles" : rate == 50 ? "Half as many random battles"
                : rate == 200 ? "Twice as many random battles" : "Normal random battles");
    }

    private void command(int cmd) {
        switch (cmd) {
            case CMD_MENU:
                commands.menu();
                break;
            case CMD_SAVE:
                commands.save(this::note);
                break;
            case CMD_LOAD:
                commands.load(this::note);
                break;
            case CMD_SPEED:                     // the next speed, as R3 steps it: 1×, 2×, 3×, 4×, 1×
                commands.set(SET_SPEED, 0);
                speedNote(battleSpeed() % 4 + 1);
                break;
            case CMD_BATTLES:
                setEncounters(MainActivity.nextEncounters(encounters()));
                break;
            case CMD_AUTO:                      // the snapshot shows the switch on its next poll
                commands.set(SET_AUTO, 0);
                note(autoOn() ? "Auto off" : "Auto on: battles play at 4×");
                break;
        }
    }

    // ---- the party ----------------------------------------------------------------------------

    /** The party in the order the game lists it: by party, then battle slot. */
    private List<JSONObject> members() {
        List<JSONObject> list = new ArrayList<>();
        JSONArray all = chars();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null) list.add(o);
        }
        list.sort((a, b) -> a.optInt("party") != b.optInt("party") ? a.optInt("party") - b.optInt("party")
                : a.optInt("slot") - b.optInt("slot"));
        return list;
    }

    private void drawPartyColumn(Canvas c, RectF col, float u) {
        List<JSONObject> list = members();
        float gap = 10 * u, cardH = (col.height() - 3 * gap) / 4;
        for (int i = 0; i < Math.min(list.size(), 4); i++) {
            RectF r = new RectF(col.left, col.top + i * (cardH + gap), col.right, col.top + i * (cardH + gap) + cardH);
            JSONObject o = list.get(i);
            boolean sel = session.tab == TAB_PARTY && session.member == o.optInt("i");
            window(c, r, u, pressedOn(r) || sel);
            drawCard(c, r, o, u);
            int id = o.optInt("i");
            hits.add(new Hit(r, () -> {
                session.member = id;
                show(TAB_PARTY);
            }, true));
        }
    }

    private void drawCard(Canvas c, RectF r, JSONObject o, float u) {
        float in = 14 * u, size = Math.min(r.height() - 2 * in, 120 * u);
        RectF face = new RectF(r.left + in, r.top + (r.height() - size) / 2, r.left + in + size, r.top + (r.height() + size) / 2);
        drawFace(c, face, o, u);
        float x = face.right + 16 * u, right = r.right - in;
        int st1 = o.optInt("st1"), hp = o.optInt("hp"), mhp = o.optInt("mhp"), mp = o.optInt("mp"), mmp = o.optInt("mmp");
        boolean ko = (st1 & 0x80) != 0 || (mhp > 0 && hp == 0);
        float nameY = r.top + r.height() * 0.30f;
        label(c, "Lv " + o.optInt("lv"), right, nameY, 24 * u, LABEL, Paint.Align.RIGHT, regular);
        text.setTextSize(24 * u);
        float lvW = text.measureText("Lv " + o.optInt("lv")) + 12 * u;
        label(c, ellipsize(memberName(o), right - x - lvW, 30 * u, bold), x, nameY, 30 * u, ko ? HP_CRIT : TEXT, Paint.Align.LEFT, bold);
        double f = mhp > 0 ? (double) hp / mhp : 0;
        int hpColor = ko || f < 0.25 ? HP_CRIT : f < 0.5 ? HP_LOW : HP_BAR;
        float y1 = r.top + r.height() * 0.58f, y2 = r.top + r.height() * 0.84f;
        statBar(c, "HP", hp, mhp, f, hpColor, x, right, y1, u);
        if (mmp > 0) statBar(c, "MP", mp, mmp, (double) mp / mmp, MP_BAR, x, right, y2, u);
        else {
            String tags = statusTags(st1, ko);
            if (!tags.isEmpty()) label(c, tags, x, y2, 22 * u, HP_LOW, Paint.Align.LEFT, regular);
        }
    }

    private void statBar(Canvas c, String name, int value, int max, double f, int color, float x, float right, float y, float u) {
        label(c, name, x, y, 22 * u, LABEL, Paint.Align.LEFT, regular);
        String v = value + "/" + max;
        text.setTextSize(24 * u);
        float vw = text.measureText(v);
        label(c, v, right, y, 24 * u, TEXT, Paint.Align.RIGHT, regular);
        float bx = x + 44 * u, bw = right - vw - 14 * u - bx;
        if (bw > 20 * u) bar(c, bx, y - 13 * u, bw, 10 * u, f, color);
    }

    private void drawFace(Canvas c, RectF r, JSONObject o, float u) {
        CompanionArt.Portrait portrait = session.art == null ? null : session.art.face(o.optInt("gfx", -1), this::postInvalidate);
        if (portrait != null) {
            portrait.draw(c, r, bitmapPaint);
        } else {
            paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, 0xFF3A4EA8, 0xFF141C58, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, 8 * u, 8 * u, paint);
            paint.setShader(null);
            String n = memberName(o);
            label(c, n.isEmpty() ? "?" : n.substring(0, 1), r.centerX(), r.centerY() + 16 * u, 46 * u, LABEL, Paint.Align.CENTER, bold);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * u);
        paint.setColor(FRAME);
        c.drawRoundRect(r, 8 * u, 8 * u, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private static String memberName(JSONObject o) {
        String name = o.optString("name");
        if (!name.isEmpty()) return name;
        int actor = o.optInt("actor", -1);
        if (actor >= 0 && actor < NAMES.length) return NAMES[actor];
        return "Guest";
    }

    private void drawParty(Canvas c, RectF in, float u) {
        List<JSONObject> list = members();
        if (list.isEmpty()) {
            empty(c, in, "No party yet", u);
            return;
        }
        JSONObject o = list.get(0);
        for (JSONObject m : list) if (m.optInt("i") == session.member) o = m;
        session.member = o.optInt("i");
        RectF face = new RectF(in.left, in.top, in.left + 132 * u, in.top + 132 * u);
        drawFace(c, face, o, u);
        float x = face.right + 22 * u;
        label(c, memberName(o), x, in.top + 44 * u, 38 * u, TEXT, Paint.Align.LEFT, bold);
        String sub = "Lv " + o.optInt("lv") + "   ·   " + (o.optInt("row") == 1 ? "Back row" : "Front row");
        String tags = statusTags(o.optInt("st1"), (o.optInt("st1") & 0x80) != 0);
        label(c, tags.isEmpty() ? sub : sub + "   ·   " + tags, x, in.top + 84 * u, 26 * u, LABEL, Paint.Align.LEFT, regular);
        label(c, "EXP " + String.format(Locale.US, "%,d", o.optInt("exp")), x, in.top + 122 * u, 26 * u, TEXT, Paint.Align.LEFT, regular);
        float mid = in.centerX(), y = in.top + 190 * u, row = 46 * u;
        JSONArray stats = o.optJSONArray("stats"), gear = o.optJSONArray("gear");
        detail(c, "HP", o.optInt("hp") + " / " + o.optInt("mhp"), in.left, mid - 24 * u, y, u);
        detail(c, "MP", o.optInt("mp") + " / " + o.optInt("mmp"), in.left, mid - 24 * u, y + row, u);
        for (int i = 0; stats != null && i < STATS.length; i++) {
            detail(c, STATS[i], Integer.toString(stats.optInt(i)), in.left, mid - 24 * u, y + (i + 2) * row, u);
        }
        for (int i = 0; gear != null && i < SLOTS.length; i++) {
            detail(c, SLOTS[i], session.data.item(gear.optInt(i, -1)), mid + 24 * u, in.right, y + i * row, u);
        }
        detail(c, "Esper", session.data.esper(o.optInt("esper", 255)), mid + 24 * u, in.right, y + 6 * row, u);
        if (list.size() > 1) {
            label(c, "Tap a party member on the left to see them here", in.centerX(), in.bottom - 6 * u, 22 * u, DIM, Paint.Align.CENTER, regular);
        }
    }

    private void detail(Canvas c, String title, String value, float left, float right, float y, float u) {
        label(c, title, left, y, 24 * u, LABEL, Paint.Align.LEFT, regular);
        text.setTextSize(24 * u);
        float tw = text.measureText(title) + 16 * u;
        label(c, ellipsize(value, right - left - tw, 27 * u, regular), right, y, 27 * u, TEXT, Paint.Align.RIGHT, regular);
        rowLine(c, left, right, y + 14 * u, u);
    }

    // ---- panels -------------------------------------------------------------------------------

    private void drawFoes(Canvas c, RectF in, float u) {
        JSONArray foes = state.optJSONArray("foes");
        label(c, "Enemies", in.left, in.top + 30 * u, 30 * u, TEXT, Paint.Align.LEFT, bold);
        if (foes == null || foes.length() == 0) {
            empty(c, in, "No enemies left", u);
            return;
        }
        listRect.set(in.left, in.top + 50 * u, in.right, in.bottom);
        float rh = 88 * u, start = listRect.top - scroll;
        for (int i = 0; i < foes.length(); i++) {
            JSONObject e = foes.optJSONObject(i);
            if (e == null) continue;
            float y = start + i * rh;
            int hp = e.optInt("hp"), mhp = e.optInt("mhp");
            double f = mhp > 0 ? (double) hp / mhp : 0;
            label(c, session.data.monster(e.optInt("id")), in.left, y + 36 * u, 28 * u, hp == 0 ? DIM : TEXT, Paint.Align.LEFT, bold);
            label(c, hp + " / " + mhp, in.right, y + 36 * u, 26 * u, TEXT, Paint.Align.RIGHT, regular);
            bar(c, in.left, y + 52 * u, in.width(), 12 * u, f, hp == 0 ? HP_CRIT : f < 0.25 ? HP_CRIT : f < 0.5 ? HP_LOW : HP_BAR);
            rowLine(c, in.left, in.right, y + rh - 6 * u, u);
        }
        contentH = foes.length() * rh;
    }

    // ---- the touch battle menu (Auto in battle) -----------------------------------------------
    // The game's own battle menu, mirrored ("bm" in the snapshot): whose turn, the command list,
    // the Item list, the target list. A tap moves the game's cursor there and presses OK (the
    // native side measures the cursor after every press), so the pad and taps can be mixed.

    private void battle(int op, int arg) {
        battleRequest = commands.battle(op, arg);
    }

    private void drawBattle(Canvas c, RectF in, float u) {
        JSONObject bm = state.optJSONObject("bm");
        if (bm == null) {
            drawFoes(c, in, u);
            return;
        }
        float gap = 12 * u, y = in.top;
        // the enemies: one small tile each
        JSONArray foes = state.optJSONArray("foes");
        int nf = foes == null ? 0 : foes.length();
        if (nf > 0) {
            int cols = Math.min(3, nf), rows = Math.min(2, (nf + cols - 1) / cols);
            float tw = (in.width() - (cols - 1) * 10 * u) / cols, th = 64 * u;
            for (int i = 0; i < Math.min(nf, cols * 2); i++) {
                JSONObject e = foes.optJSONObject(i);
                if (e == null) continue;
                float x = in.left + (i % cols) * (tw + 10 * u), ty = y + (i / cols) * (th + 8 * u);
                int hp = e.optInt("hp"), mhp = e.optInt("mhp");
                double f = mhp > 0 ? (double) hp / mhp : 0;
                label(c, ellipsize(session.data.monster(e.optInt("id")), tw * 0.62f, 24 * u, bold), x, ty + 26 * u, 24 * u,
                        hp == 0 ? DIM : TEXT, Paint.Align.LEFT, bold);
                label(c, Integer.toString(hp), x + tw, ty + 26 * u, 22 * u, TEXT, Paint.Align.RIGHT, regular);
                bar(c, x, ty + 38 * u, tw, 10 * u, f, f < 0.25 ? HP_CRIT : f < 0.5 ? HP_LOW : HP_BAR);
            }
            y += rows * (th + 8 * u);
            rowLine(c, in.left, in.right, y, u);
            y += gap;
        }
        // whose turn
        int slot = bm.optInt("slot", -1), mode = bm.optInt("mode");
        JSONObject who = memberInSlot(slot);
        String turn = slot < 0 ? "Waiting for a turn…" : (who == null ? "Slot " + (slot + 1) : memberName(who)) + "'s turn";
        label(c, turn, in.left, y + 34 * u, 34 * u, slot < 0 ? DIM : GOLD, Paint.Align.LEFT, bold);
        y += 58 * u;
        // OK and Back, for anything the buttons above do not cover (the controller moves the hand)
        float padH = 78 * u;
        RectF padRow = new RectF(in.left, in.bottom - padH, in.right, in.bottom);
        drawPadRow(c, padRow, u);
        RectF menu = new RectF(in.left, y, in.right, padRow.top - gap);
        if (slot < 0) {
            empty(c, menu, "The menu comes up here on a character's turn", u);
        } else if (mode == MODE_COMMANDS) {
            drawCommandButtons(c, menu, bm, u);
        } else if (mode == MODE_LIST && bm.optInt("chosen") == CMD_ITEMS) {
            drawBattleItems(c, menu, bm, u);
        } else if (mode == MODE_LIST) {
            empty(c, menu, "Choose on the game screen with the controller, then OK", u);
        } else if (mode == MODE_TARGETS) {
            drawTargets(c, menu, bm, u);
        } else {
            empty(c, menu, "…", u);
        }
    }

    /** The party member fighting in battle slot `slot`, or null. */
    private JSONObject memberInSlot(int slot) {
        if (slot < 0) return null;
        for (JSONObject m : members()) if (m.optInt("slot") == slot) return m;
        return null;
    }

    private void drawCommandButtons(Canvas c, RectF r, JSONObject bm, float u) {
        JSONArray cmds = bm.optJSONArray("cmds");
        List<int[]> list = new ArrayList<>();               // {place in the game's list, command}
        for (int i = 0; cmds != null && i < cmds.length(); i++) {
            int id = cmds.optInt(i, 255);
            if (id != 255 && session.data.hasCommand(id)) list.add(new int[] {i, id});   // the game hides unnamed ones too
        }
        if (list.isEmpty()) {
            empty(c, r, "No commands", u);
            return;
        }
        int cols = 2, rows = (list.size() + 1) / 2, cur = bm.optInt("cur", -1);
        float gap = 12 * u, bw = (r.width() - gap) / cols, bh = Math.min(120 * u, (r.height() - (rows - 1) * gap) / rows);
        for (int k = 0; k < list.size(); k++) {
            int place = list.get(k)[0], id = list.get(k)[1];
            float x = r.left + (k % cols) * (bw + gap), y = r.top + (k / cols) * (bh + gap);
            RectF b = new RectF(x, y, x + bw, y + bh);
            bigButton(c, b, session.data.command(id), place == cur, u, () -> battle(BM_COMMAND, place));
        }
    }

    /** The target list: the game reuses the command list's places for its targets (each one's
     *  ID: a party member's actor ID first). A tap moves the hand there and confirms. */
    private void drawTargets(Canvas c, RectF r, JSONObject bm, float u) {
        JSONArray ids = bm.optJSONArray("cmds");
        List<String> names = targetNames(bm);
        int cur = bm.optInt("cur", -1);
        float gap = 12 * u, y = r.top;
        label(c, "Choose who", r.left, y + 30 * u, 28 * u, TEXT, Paint.Align.LEFT, regular);
        y += 48 * u;
        int cols = 2, rows = Math.max(1, (names.size() + 1) / 2);
        float bw = (r.width() - gap) / cols, bh = Math.min(96 * u, (r.bottom - y - (rows - 1) * gap) / rows);
        for (int k = 0; k < names.size(); k++) {
            int place = k;
            float x = r.left + (k % cols) * (bw + gap), by = y + (k / cols) * (bh + gap);
            bigButton(c, new RectF(x, by, x + bw, by + bh), names.get(k), place == cur, u, () -> battle(BM_TARGET, place));
        }
        if (names.isEmpty()) label(c, "Move the hand with the controller, then OK", r.left, y + 30 * u, 26 * u, DIM, Paint.Align.LEFT, regular);
    }

    /** The target list's names, by place: the game puts the targets at the front of the command
     *  list's places, so they are named only when that front is exactly the party (by battle slot:
     *  "party" in "bm") or exactly the enemies (by monster ID). Empty when neither fits. */
    private List<String> targetNames(JSONObject bm) {
        List<String> names = new ArrayList<>();
        JSONArray ids = bm.optJSONArray("cmds"), slots = bm.optJSONArray("party"), foes = state.optJSONArray("foes");
        if (ids == null) return names;
        List<Integer> party = new ArrayList<>();
        for (int i = 0; slots != null && i < slots.length(); i++) if (slots.optInt(i, 255) != 255) party.add(slots.optInt(i));
        boolean allies = !party.isEmpty() && ids.length() >= party.size();
        for (int k = 0; allies && k < party.size(); k++) allies = ids.optInt(k) == party.get(k);
        if (allies) {
            for (int id : party) {
                String name = "Ally";
                for (JSONObject m : members()) if (m.optInt("actor", -1) == id) name = memberName(m);
                names.add(name);
            }
            return names;
        }
        int nf = foes == null ? 0 : foes.length();
        boolean enemies = nf > 0 && ids.length() >= nf;
        for (int k = 0; enemies && k < nf; k++) enemies = ids.optInt(k) == (foes.optJSONObject(k).optInt("id") & 0xFF);
        for (int k = 0; enemies && k < nf; k++) names.add(session.data.monster(foes.optJSONObject(k).optInt("id")));
        return names;
    }

    /** The Item list the game opened, in its order: the inventory, either all of it or only what is
     *  used from a battle (the native side checks which by the list's length). */
    private void drawBattleItems(Canvas c, RectF r, JSONObject bm, float u) {
        List<int[]> shown = battleItems(bm.optInt("list"));
        if (shown.isEmpty()) {
            empty(c, r, "No items", u);
            return;
        }
        listRect.set(r);
        int cols = 2, cur = bm.optInt("lcur", -1);
        float gap = 10 * u, cw = (r.width() - gap) / cols, rh = 72 * u, start = r.top - scroll;
        for (int i = 0; i < shown.size(); i++) {
            int id = shown.get(i)[0], count = shown.get(i)[1];
            float x = r.left + (i % cols) * (cw + gap), y = start + (i / cols) * (rh + 8 * u);
            if (y + rh < r.top - 4 * u || y > r.bottom + 4 * u) continue;
            RectF b = new RectF(x, y, x + cw, y + rh);
            boolean at = i == cur;
            deckButton(c, b, at, pressedOn(b), u);
            String n = Integer.toString(count);
            text.setTextSize(26 * u);
            float nw = text.measureText(n) + 24 * u;
            label(c, ellipsize(session.data.item(id), cw - nw - 24 * u, 28 * u, bold), b.left + 18 * u, b.centerY() + 10 * u,
                    28 * u, at ? GOLD : TEXT, Paint.Align.LEFT, bold);
            label(c, n, b.right - 18 * u, b.centerY() + 10 * u, 26 * u, LABEL, Paint.Align.RIGHT, regular);
            RectF hit = new RectF(b);
            if (hit.intersect(r)) hits.add(new Hit(hit, () -> battle(BM_ITEM, id), true));
        }
        contentH = ((shown.size() + cols - 1) / cols) * (rh + 8 * u);
    }

    /** The Items tab: in battle the Item command with that item (then its target is chosen);
     *  in the field the game's own menu uses it (FF6_BATTLE_FIELD_ITEM). */
    private void useItem(int id) {
        if (battle()) {
            battle(BM_ITEM, id);
            show(TAB_AUTO);
        } else {
            pickItem = id;                          // then who gets it, as the game's Items menu asks
            commands.set(SET_SOUND, SOUND_SELECT);
            invalidate();
        }
    }

    /** The current party in the order the game's Items menu lists it (by battle slot). */
    private List<JSONObject> currentParty() {
        int party = state.optInt("cparty", 0);
        List<JSONObject> all = members(), list = new ArrayList<>();
        for (JSONObject m : all) if (m.optInt("party") == party) list.add(m);
        if (list.isEmpty() && !all.isEmpty()) {     // the party number did not match: the first party
            int first = all.get(0).optInt("party");
            for (JSONObject m : all) if (m.optInt("party") == first) list.add(m);
        }
        list.sort((a, b) -> a.optInt("slot") - b.optInt("slot"));
        return list;
    }

    /** "Use <item> on…": the party as the game's Items menu shows it; a tap uses it there. */
    private void drawItemTarget(Canvas c, RectF panel, float u) {
        RectF box = new RectF(panel.left + 30 * u, panel.top + 40 * u, panel.right - 30 * u, panel.bottom - 40 * u);
        paint.setShader(null);
        paint.setColor(0xC0000010);
        c.drawRect(panel, paint);
        window(c, box, u, false);
        hits.add(new Hit(panel, () -> { }, false));                 // taps outside the buttons do nothing
        int id = pickItem;
        label(c, ellipsize("Use " + session.data.item(id) + " on…", box.width() - 48 * u, 32 * u, bold), box.left + 24 * u,
                box.top + 52 * u, 32 * u, GOLD, Paint.Align.LEFT, bold);
        List<JSONObject> party = currentParty();
        float gap = 12 * u, y = box.top + 80 * u, bh = Math.min(104 * u, (box.height() - 200 * u) / Math.max(1, party.size()));
        for (int k = 0; k < party.size(); k++) {
            JSONObject m = party.get(k);
            int battleSlot = m.optInt("slot");                    // the game names party members by battle slot
            RectF b = new RectF(box.left + 24 * u, y + k * (bh + gap), box.right - 24 * u, y + k * (bh + gap) + bh);
            deckButton(c, b, false, pressedOn(b), u);
            label(c, memberName(m), b.left + 24 * u, b.centerY() + 11 * u, 32 * u, TEXT, Paint.Align.LEFT, bold);
            String hp = "HP " + m.optInt("hp") + "/" + m.optInt("mhp") + (m.optInt("mmp") > 0 ? "   MP " + m.optInt("mp") + "/" + m.optInt("mmp") : "");
            label(c, hp, b.right - 24 * u, b.centerY() + 10 * u, 26 * u, LABEL, Paint.Align.RIGHT, regular);
            hits.add(new Hit(b, () -> {
                pickItem = -1;
                commands.set(SET_SOUND, SOUND_SELECT);
                battle(BM_FIELD_ITEM, id | battleSlot << 12);
                note("Using " + session.data.item(id) + "…");
            }, true));
        }
        RectF cancel = new RectF(box.right - 24 * u - 240 * u, box.bottom - 96 * u, box.right - 24 * u, box.bottom - 20 * u);
        bigButton(c, cancel, "Cancel", false, u, () -> {
            pickItem = -1;
            invalidate();
        });
    }

    /** The inventory as the battle Item list shows it: {item, count}. */
    private List<int[]> battleItems(int listed) {
        List<int[]> all = new ArrayList<>(), usable = new ArrayList<>();
        JSONArray items = state.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONArray it = items.optJSONArray(i);
            if (it == null) continue;
            int id = it.optInt(0), count = it.optInt(1);
            all.add(new int[] {id, count});
            if (id >= 0xE7 && id <= 0xFE) usable.add(new int[] {id, count});
        }
        return listed == usable.size() && listed != all.size() ? usable : all;
    }

    /** OK and Back under the battle menu. The arrows are gone: the controller moves the hand. */
    private void drawPadRow(Canvas c, RectF r, float u) {
        String[] labels = {"OK", "Back"};
        int[] buttons = {PAD_A, PAD_B};
        float gap = 10 * u, bw = (r.width() - gap * (labels.length - 1)) / labels.length;
        for (int i = 0; i < labels.length; i++) {
            RectF b = new RectF(r.left + i * (bw + gap), r.top, r.left + i * (bw + gap) + bw, r.bottom);
            int button = buttons[i];
            deckButton(c, b, false, pressedOn(b), u);
            label(c, labels[i], b.centerX(), b.centerY() + 11 * u, 30 * u, TEXT, Paint.Align.CENTER, bold);
            hits.add(new Hit(b, () -> battle(BM_PAD, button), true));
        }
    }

    /** A large command button; `at` outlines it in gold (the game's cursor is there). */
    private void bigButton(Canvas c, RectF b, String text, boolean at, float u, Runnable run) {
        deckButton(c, b, at, pressedOn(b), u);
        label(c, text, b.centerX(), b.centerY() + 13 * u, fit(text, b.width() - 24 * u, 36 * u, bold), at ? GOLD : TEXT,
                Paint.Align.CENTER, bold);
        hits.add(new Hit(b, run, true));
    }

    private void drawItems(Canvas c, RectF in, float u) {
        JSONArray items = state.optJSONArray("items");
        if (items == null || items.length() == 0) {
            empty(c, in, "No items", u);
            return;
        }
        listRect.set(in);
        int cols = 2;
        float colGap = 28 * u, cw = (in.width() - colGap) / cols, rh = 52 * u, start = in.top - scroll;
        for (int i = 0; i < items.length(); i++) {
            JSONArray it = items.optJSONArray(i);
            if (it == null) continue;
            float x = in.left + (i % cols) * (cw + colGap), y = start + (i / cols) * rh;
            if (y + rh < in.top - 4 * u || y > in.bottom + 4 * u) continue;
            String count = String.valueOf(it.optInt(1));
            text.setTextSize(26 * u);
            float nw = text.measureText(count) + 16 * u;
            label(c, ellipsize(session.data.item(it.optInt(0)), cw - nw, 26 * u, regular), x, y + rh / 2 + 9 * u,
                    26 * u, TEXT, Paint.Align.LEFT, regular);
            label(c, count, x + cw, y + rh / 2 + 9 * u, 26 * u, LABEL, Paint.Align.RIGHT, regular);
            if (i % cols == cols - 1 || i == items.length() - 1) rowLine(c, in.left, in.right, y + rh, u);
            int id = it.optInt(0);
            RectF hit = new RectF(x, y, x + cw, y + rh);
            if (hit.intersect(in)) hits.add(new Hit(hit, () -> useItem(id), true));
        }
        contentH = ((items.length() + cols - 1) / cols) * rh;
    }

    /** A setting's name on the left and its choices on the right, the chosen one lit. */
    private void optionRow(Canvas c, RectF in, float top, float h, String name, String[] options, int chosen,
                           java.util.function.IntConsumer pick, float u) {
        float nameW = Math.min(250 * u, in.width() * 0.34f), gap = 10 * u;
        label(c, name, in.left, top + h / 2 + 10 * u, fit(name, nameW - 14 * u, 28 * u, regular), TEXT,
                Paint.Align.LEFT, regular);
        float x0 = in.left + nameW, ow = (in.right - x0 - (options.length - 1) * gap) / options.length;
        for (int i = 0; i < options.length; i++) {
            int choice = i;
            RectF r = new RectF(x0 + i * (ow + gap), top, x0 + i * (ow + gap) + ow, top + h);
            boolean on = i == chosen;
            deckButton(c, r, on, pressedOn(r), u);
            label(c, options[i], r.centerX(), r.centerY() + 9 * u, fit(options[i], r.width() - 12 * u, 26 * u, bold),
                    on ? GOLD : TEXT, Paint.Align.CENTER, bold);
            hits.add(new Hit(r, () -> pick.accept(choice), true));
        }
    }

    private void drawKeys(Canvas c, RectF in, float u) {
        JSONArray keys = state.optJSONArray("keys");
        if (keys == null || keys.length() == 0) {
            empty(c, in, "No key items yet", u);
            return;
        }
        listRect.set(in);
        float rh = 52 * u, start = in.top - scroll;
        for (int i = 0; i < keys.length(); i++) {
            float y = start + i * rh;
            label(c, session.data.keyItem(keys.optInt(i)), in.left, y + rh / 2 + 9 * u, 27 * u, TEXT, Paint.Align.LEFT, regular);
            rowLine(c, in.left, in.right, y + rh, u);
        }
        contentH = keys.length() * rh;
    }

    private void drawExtras(Canvas c, RectF in, float u) {
        // the deck's two boosters, every choice in view
        float bh = 72 * u, second = in.top + bh + 14 * u;
        optionRow(c, in, in.top, bh, "Battle speed (R3)", new String[]{"1×", "2×", "3×", "4×"}, battleSpeed() - 1,
                i -> {
                    commands.set(SET_SPEED, i + 1);
                    speedNote(i + 1);
                }, u);
        int rate = 2;
        for (int i = 0; i < RATES.length; i++) if (RATES[i] == encounters()) rate = i;
        optionRow(c, in, second, bh, "Random battles", RATE_NAMES, rate, i -> setEncounters(RATES[i]), u);

        // what the game keeps track of
        JSONObject k = state.optJSONObject("counters");
        String[][] rows = {
                {"Steps", String.format(Locale.US, "%,d", state.optLong("steps"))},
                {"Espers", k == null ? "-" : k.optInt("espers") + " / 27"},
                {"Bushido (Cyan)", k == null ? "-" : k.optInt("bushido") + " / 8"},
                {"Blitzes (Sabin)", k == null ? "-" : k.optInt("blitz") + " / 8"},
                {"Lores (Strago)", k == null ? "-" : k.optInt("lores") + " / 24"},
                {"Rages (Gau)", k == null ? "-" : String.valueOf(k.optInt("rages"))},
                {"Dances (Mog)", k == null ? "-" : k.optInt("dances") + " / 8"},
        };
        float y = second + bh + 24 * u, rh = Math.min(54 * u, (in.bottom - y) / rows.length);
        for (int i = 0; i < rows.length; i++) {
            float ry = y + i * rh, fs = Math.min(28 * u, rh * 0.55f);
            label(c, rows[i][0], in.left, ry + rh / 2 + fs * 0.36f, fs, LABEL, Paint.Align.LEFT, regular);
            label(c, rows[i][1], in.right, ry + rh / 2 + fs * 0.36f, fs, TEXT, Paint.Align.RIGHT, regular);
            if (i < rows.length - 1) rowLine(c, in.left, in.right, ry + rh, u);
        }
    }

    private void drawJournal(Canvas c, RectF in, float u) {
        label(c, "Journal", in.left, in.top + 30 * u, 30 * u, TEXT, Paint.Align.LEFT, bold);
        label(c, "Visited this session", in.right, in.top + 30 * u, 24 * u, LABEL, Paint.Align.RIGHT, regular);
        int count = session.routes.size();
        if (count == 0) {
            empty(c, in, "Places appear as you explore", u);
            return;
        }
        listRect.set(in.left, in.top + 50 * u, in.right, in.bottom);
        List<Integer> visited = new ArrayList<>(session.routes.keySet());
        float rh = 56 * u, start = listRect.top - scroll;
        for (int i = 0; i < count; i++) {
            float y = start + i * rh;
            int id = visited.get(count - 1 - i);
            label(c, session.data.place(id), in.left, y + rh / 2 + 9 * u, 27 * u, TEXT, Paint.Align.LEFT, regular);
            label(c, id == map ? "Here" : "Show route", in.right, y + rh / 2 + 9 * u, 24 * u, LABEL, Paint.Align.RIGHT, regular);
            rowLine(c, in.left, in.right, y + rh, u);
            RectF row = new RectF(in.left, y, in.right, y + rh);
            if (row.intersect(listRect)) hits.add(new Hit(row, () -> viewRoute(id), false));
        }
        contentH = count * rh;
    }

    // ---- the Guide tab -------------------------------------------------------------------------

    /** A line of a zone's checklist: a heading (with its All/None keys), text, or a tickable entry. */
    private static final class GuideRow {
        static final int HEAD = 0, TEXT = 1, CHECK = 2;
        final int kind, color;
        final String main, sub, key;
        final List<String> all;
        int face = -1;                           // a bestiary entry's number, for its picture

        GuideRow(int kind, String main, String sub, String key, int color, List<String> all) {
            this.kind = kind;
            this.main = main;
            this.sub = sub;
            this.key = key;
            this.color = color;
            this.all = all;
        }
    }

    private void drawGuide(Canvas c, RectF in, float u) {
        GuideData g = session.guide;
        if (g == null) {
            empty(c, in, "Loading the guide…", u);
        } else if (g.zones == null || g.zones.length() == 0) {
            empty(c, in, "No guide data: run tools/prepare_guide.py and rebuild", u);
        } else {
            followParty(g);
            if (session.guideZone >= 0 && session.guideZone < g.zones.length())
                drawGuideZone(c, in, g, g.zones.optJSONObject(session.guideZone), u);
            else drawGuideList(c, in, g, u);
        }
    }

    /** On entering an area (or opening the tab) the Guide shows its zone; ticking inside one never moves it. */
    private void followParty(GuideData g) {
        int at = state.optInt("map", -1);
        if (at == session.guideMap || at <= 1 || battle()) return;     // the world maps have no zone of their own
        session.guideMap = at;
        int z = g.zoneFor(session.data.place(at), session.world);
        if (z < 0 || z == session.guideZone) return;
        if (session.guideZone < 0) session.guideListScroll = scroll;
        session.guideZone = z;
        scroll = 0;
    }

    private static int pct(int[] nd) {
        return nd[1] <= 0 ? 0 : Math.min(100, Math.round(100f * nd[0] / nd[1]));
    }

    /** The totals across the game, then every zone with its progress; tap one to open it. */
    private void drawGuideList(Canvas c, RectF in, GuideData g, float u) {
        int[][] p = g.progress();
        int overall = (pct(p[0]) + pct(p[1]) + pct(p[2]) + pct(p[3])) / 4;
        String[] names = {"Overall", "Bestiary", "Chests (" + GuideData.CHEST_GOAL + " count)", "Hidden", "Map dots"};
        float gap = 16 * u, cw = (in.width() - 4 * gap) / 5;
        for (int i = 0; i < 5; i++) {
            float x = in.left + i * (cw + gap);
            int[] nd = i == 0 ? new int[]{overall, 100} : p[i - 1];
            boolean done = nd[0] >= nd[1] && nd[1] > 0;
            String value = i == 0 ? overall + "%" : nd[0] + " / " + nd[1];
            label(c, names[i], x, in.top + 22 * u, fit(names[i], cw, 21 * u, regular), LABEL, Paint.Align.LEFT, regular);
            label(c, value, x, in.top + 56 * u, fit(value, cw, 28 * u, bold), done ? GOLD : TEXT, Paint.Align.LEFT, bold);
            bar(c, x, in.top + 68 * u, cw, 8 * u, nd[1] <= 0 ? 0 : (double) nd[0] / nd[1], done ? GOLD : HP_BAR);
        }
        listRect.set(in.left, in.top + 92 * u, in.right, in.bottom);
        rowLine(c, in.left, in.right, listRect.top, u);
        float rh = 78 * u, start = listRect.top - scroll, barW = 140 * u;
        int n = g.zones.length();
        for (int i = 0; i < n; i++) {
            float y = start + i * rh;
            if (y + rh < listRect.top || y > listRect.bottom) continue;
            JSONObject z = g.zones.optJSONObject(i);
            int[] d = g.zoneDone(z);
            boolean done = d[1] > 0 && d[0] == d[1], ponr = z.optBoolean("ponr"), once = z.optBoolean("oneTime");
            String name = (i + 1) + ". " + z.optString("name");
            label(c, ellipsize(name, in.width() - barW - 40 * u, 27 * u, regular), in.left, y + 34 * u, 27 * u,
                    done ? GOLD : TEXT, Paint.Align.LEFT, regular);
            String tags = ("WoB".equals(z.optString("world")) ? "World of Balance" : "World of Ruin")
                    + (ponr ? " · Point of no return" : once ? " · One-time area" : "");
            label(c, tags, in.left, y + 64 * u, 21 * u, ponr || once ? HP_LOW : LABEL, Paint.Align.LEFT, regular);
            if (d[1] > 0) {
                label(c, d[0] + " / " + d[1], in.right, y + 34 * u, 24 * u, done ? GOLD : LABEL, Paint.Align.RIGHT, regular);
                bar(c, in.right - barW, y + 50 * u, barW, 8 * u, (double) d[0] / d[1], done ? GOLD : HP_BAR);
            }
            rowLine(c, in.left, in.right, y + rh, u);
            int zone = i;
            RectF row = new RectF(in.left, y, in.right, y + rh);
            if (row.intersect(listRect)) hits.add(new Hit(row, () -> {
                session.guideListScroll = scroll;
                session.guideZone = zone;
                scroll = 0;
                invalidate();
            }, true));
        }
        contentH = n * rh;
    }

    /** One zone: its story, then map dots, recruits, espers, Lores, chests, hidden items and bestiary. */
    private void drawGuideZone(Canvas c, RectF in, GuideData g, JSONObject z, float u) {
        RectF back = new RectF(in.left, in.top, in.left + 150 * u, in.top + 56 * u);
        deckButton(c, back, false, pressedOn(back), u);
        label(c, "‹ Zones", back.centerX(), back.centerY() + 9 * u, 26 * u, TEXT, Paint.Align.CENTER, bold);
        hits.add(new Hit(back, () -> {
            session.guideZone = -1;
            scroll = session.guideListScroll;
            invalidate();
        }, true));
        int[] d = g.zoneDone(z);
        String count = d[1] > 0 ? d[0] + " / " + d[1] : "";
        text.setTextSize(24 * u);
        float countW = text.measureText(count) + 20 * u;
        label(c, ellipsize(z.optString("name"), in.right - back.right - 24 * u - countW, 34 * u, title),
                back.right + 20 * u, back.centerY() + 12 * u, 34 * u, GOLD, Paint.Align.LEFT, title);
        label(c, count, in.right, back.centerY() + 9 * u, 24 * u, d[1] > 0 && d[0] == d[1] ? GOLD : LABEL,
                Paint.Align.RIGHT, regular);

        if (guideRowsZone != session.guideZone) {
            guideRows = guideRows(z);
            guideRowsZone = session.guideZone;
        }
        listRect.set(in.left, back.bottom + 14 * u, in.right, in.bottom);
        float y = listRect.top - scroll, w = in.width(), box = 32 * u, textX = in.left + box + 18 * u;
        for (GuideRow r : guideRows) {
            float h;
            if (r.kind == GuideRow.HEAD) {
                h = 62 * u;
                if (y + h >= listRect.top && y <= listRect.bottom) {
                    label(c, r.main, in.left, y + 42 * u, fit(r.main, w - 140 * u, 26 * u, bold), GOLD, Paint.Align.LEFT, bold);
                    if (r.all != null) {
                        int[] nd = g.count(r.all);
                        RectF b = new RectF(in.right - 112 * u, y + 12 * u, in.right, y + 54 * u);
                        deckButton(c, b, false, pressedOn(b), u);
                        label(c, nd[0] == nd[1] ? "None" : "All", b.centerX(), b.centerY() + 8 * u, 23 * u, TEXT,
                                Paint.Align.CENTER, bold);
                        RectF hit = new RectF(b);
                        if (hit.intersect(listRect)) hits.add(new Hit(hit, () -> {
                            g.toggleAll(r.all);
                            invalidate();
                        }, true));
                    }
                }
            } else if (r.kind == GuideRow.TEXT) {
                List<String> lines = wrap(r.main, w, 23 * u, regular);
                h = lines.size() * 31 * u + 12 * u;
                for (int i = 0; i < lines.size(); i++) {
                    float ly = y + (i + 1) * 31 * u - 6 * u;
                    if (ly > listRect.top && ly - 31 * u < listRect.bottom)
                        label(c, lines.get(i), in.left, ly, 23 * u, r.color, Paint.Align.LEFT, regular);
                }
            } else {
                int[] face = r.face < 0 || session.art == null ? null : g.faces.get(r.face);
                float pic = face == null ? 0 : 96 * u, tx = textX + pic, tw = in.right - tx;
                List<String> main = wrap(r.main, tw, 25 * u, regular);
                List<String> sub = r.sub.isEmpty() ? new ArrayList<>() : wrap(r.sub, tw, 21 * u, regular);
                h = Math.max(face == null ? 60 * u : pic + 12 * u, 14 * u + main.size() * 32 * u + sub.size() * 27 * u + 10 * u);
                if (y + h >= listRect.top && y <= listRect.bottom) {
                    boolean on = g.on(r.key);
                    RectF b = new RectF(in.left + 4 * u, y + 13 * u, in.left + 4 * u + box, y + 13 * u + box);
                    paint.setShader(null);
                    if (on) {
                        paint.setColor(GOLD);
                        c.drawRoundRect(b, 6 * u, 6 * u, paint);
                        label(c, "✓", b.centerX(), b.centerY() + 10 * u, 28 * u, GOLD_INK, Paint.Align.CENTER, bold);
                    } else {
                        paint.setStyle(Paint.Style.STROKE);
                        paint.setStrokeWidth(2 * u);
                        paint.setColor(FRAME);
                        c.drawRoundRect(b, 6 * u, 6 * u, paint);
                        paint.setStyle(Paint.Style.FILL);
                    }
                    if (face != null) {
                        CompanionArt.Portrait p = session.art.monster(face[0], face[1], this::postInvalidate);
                        if (p != null) p.draw(c, new RectF(textX - 8 * u, y + 6 * u, textX - 8 * u + pic, y + 6 * u + pic), bitmapPaint);
                    }
                    float ly = y + 10 * u;
                    for (String line : main) {
                        ly += 32 * u;
                        label(c, line, tx, ly - 6 * u, 25 * u, on ? DIM : r.color, Paint.Align.LEFT, regular);
                    }
                    for (String line : sub) {
                        ly += 27 * u;
                        label(c, line, tx, ly - 5 * u, 21 * u, LABEL, Paint.Align.LEFT, regular);
                    }
                    rowLine(c, in.left, in.right, y + h, u);
                    RectF row = new RectF(in.left, y, in.right, y + h);
                    if (row.intersect(listRect)) hits.add(new Hit(row, () -> {
                        g.set(r.key, !g.on(r.key));
                        invalidate();
                    }, true));
                }
            }
            y += h;
        }
        contentH = y + scroll - listRect.top;
    }

    private List<GuideRow> guideRows(JSONObject z) {
        List<GuideRow> rows = new ArrayList<>();
        rows.add(new GuideRow(GuideRow.TEXT, z.optString("story"), "", null, TEXT, null));
        List<String[]> dots = GuideData.dots(z);
        if (!dots.isEmpty()) {
            rows.add(new GuideRow(GuideRow.HEAD, dots.size() > 1 ? "Map dots — " + dots.size() : "Map dot", "", null, GOLD, null));
            for (String[] dot : dots) rows.add(new GuideRow(GuideRow.CHECK, dot[1], dot[2], "m:" + dot[0], TEXT, null));
        }
        if (z.optBoolean("isVeldt"))
            rows.add(new GuideRow(GuideRow.TEXT, "No chests or hidden items here. The Veldt has no bestiary entries of its "
                    + "own: it is where you re-fight (and finally kill) normal enemies you already met.", "", null, DIM, null));
        JSONArray recruits = z.optJSONArray("recruits");
        if (recruits != null && recruits.length() > 0) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < recruits.length(); i++) names.add(recruits.optString(i));
            rows.add(new GuideRow(GuideRow.HEAD, "Recruits here", "", null, GOLD, null));
            rows.add(new GuideRow(GuideRow.TEXT, String.join(", ", names), "", null, TEXT, null));
        }
        for (String[] kind : new String[][]{{"espers", "Espers (Magicite)"}, {"lores", "Lores here"}}) {
            JSONArray a = z.optJSONArray(kind[0]);
            if (a == null || a.length() == 0) continue;
            rows.add(new GuideRow(GuideRow.HEAD, kind[1] + " — " + a.length(), "", null, GOLD, null));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                rows.add(new GuideRow(GuideRow.TEXT, o.optString("name") + ": " + o.optString("where"), "", null, TEXT, null));
                if (!o.optString("warn").isEmpty())
                    rows.add(new GuideRow(GuideRow.TEXT, "Warning: " + o.optString("warn"), "", null, HP_LOW, null));
            }
        }
        lootRows(rows, z, "t", "chests", "chestNote", "Treasure chests");
        lootRows(rows, z, "h", "hidden", "hiddenNote", "Hidden items");
        JSONArray enemies = z.optJSONArray("enemies");
        if (enemies != null && enemies.length() > 0) {
            int bosses = 0;
            for (int i = 0; i < enemies.length(); i++) if (enemies.optJSONObject(i).optBoolean("boss")) bosses++;
            rows.add(new GuideRow(GuideRow.HEAD, "Bestiary — " + enemies.length() + (enemies.length() == 1 ? " entry" : " entries")
                    + (bosses > 0 ? " · " + bosses + (bosses == 1 ? " boss" : " bosses") : ""), "", null, GOLD,
                    GuideData.keys(z, "e")));
            for (int i = 0; i < enemies.length(); i++) {
                JSONObject e = enemies.optJSONObject(i);
                List<String> tags = new ArrayList<>();
                if (e.optBoolean("boss")) tags.add("Boss");
                if (e.optBoolean("missable")) tags.add("Missable");
                if (!e.optString("lore").isEmpty()) tags.add("Lore: " + e.optString("lore"));
                String where = e.optString("area", e.optString("region"));
                if (!where.isEmpty()) tags.add(where);
                if (!e.optString("note").isEmpty()) tags.add(e.optString("note"));
                GuideRow row = new GuideRow(GuideRow.CHECK, "#" + e.optInt("n") + "  " + e.optString("name"), String.join(" · ", tags),
                        "e:" + e.optInt("n"), e.optBoolean("missable") ? HP_LOW : e.optBoolean("boss") ? GOLD : TEXT, null);
                row.face = e.optInt("n");
                rows.add(row);
            }
        }
        return rows;
    }

    private void lootRows(List<GuideRow> rows, JSONObject z, String prefix, String field, String noteField, String title) {
        JSONObject note = z.optJSONObject(noteField);
        JSONArray a = z.optJSONArray(field);
        if (a == null || a.length() == 0) return;
        rows.add(new GuideRow(GuideRow.HEAD, title + " — " + a.length(), "", null, GOLD, GuideData.keys(z, prefix)));
        if (note != null && !note.optString("note").isEmpty())
            rows.add(new GuideRow(GuideRow.TEXT, note.optString("note"), "", null, HP_LOW, null));
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            List<String> tags = new ArrayList<>();
            if (o.optBoolean("missable")) tags.add("Missable");
            if (o.optBoolean("revisit")) tags.add("Revisit");
            if (!o.optString("room").isEmpty()) tags.add(o.optString("room"));
            if (!o.optString("find").isEmpty()) tags.add(o.optString("find"));
            rows.add(new GuideRow(GuideRow.CHECK, o.optString("content"), String.join(" · ", tags),
                    prefix + ":" + z.optString("id") + ":" + i, o.optBoolean("missable") ? HP_LOW : TEXT, null));
        }
    }

    /** Word-wrapped lines of s that fit width at this size. */
    private List<String> wrap(String s, float width, float size, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        List<String> out = new ArrayList<>();
        int i = 0, len = s.length();
        while (i < len) {
            int end = i + Math.max(1, text.breakText(s, i, len, true, width, null));
            if (end < len) {
                int space = s.lastIndexOf(' ', end);
                if (space > i) end = space;
            }
            out.add(s.substring(i, end).trim());
            i = end;
            while (i < len && s.charAt(i) == ' ') i++;
        }
        return out;
    }

    private void viewRoute(int id) {
        show(TAB_MAP);
        if (id == map) {
            recenter();
            return;
        }
        Route route = session.routes.get(id);
        inspectedMap = id;
        centerX = route.x;
        centerY = route.y;
        follow = false;
    }

    private void drawMap(Canvas c, RectF in, float u) {
        int shown = inspectedMap >= 0 ? inspectedMap : map;
        Route route = session.routes.get(shown);
        label(c, session.data.place(shown), in.left, in.top + 30 * u, 30 * u, TEXT, Paint.Align.LEFT, bold);
        if (route == null) {
            empty(c, in, "Your route appears as you walk", u);
            return;
        }
        String position = inspectedMap >= 0 ? "Last visited tile " + route.x + ", " + route.y
                : "Area " + map + "  ·  Tile " + tileX + ", " + tileY;
        label(c, position, in.left, in.top + 64 * u, 24 * u, LABEL, Paint.Align.LEFT, regular);
        if (!follow) {
            RectF r = new RectF(in.right - 170 * u, in.top, in.right, in.top + 64 * u);
            deckButton(c, r, false, pressedOn(r), u);
            label(c, "Recenter", r.centerX(), r.centerY() + 9 * u, 26 * u, TEXT, Paint.Align.CENTER, bold);
            hits.add(new Hit(r, this::recenter, true));
        }
        mapRect.set(in.left, in.top + 84 * u, in.right, in.bottom);
        c.save();
        c.clipRect(mapRect);
        c.drawColor(0xFF0B122B);
        float size = tileSize(), mx = mapRect.centerX(), my = mapRect.centerY();
        float dx = mx - centerX * size, dy = my - centerY * size;
        paint.setShader(null);
        paint.setColor(0xFF23335C);
        paint.setStrokeWidth(Math.max(1, u));
        for (float gx = mapRect.left + ((dx - mapRect.left - size / 2) % size); gx < mapRect.right; gx += size) {
            c.drawLine(gx, mapRect.top, gx, mapRect.bottom, paint);
        }
        for (float gy = mapRect.top + ((dy - mapRect.top - size / 2) % size); gy < mapRect.bottom; gy += size) {
            c.drawLine(mapRect.left, gy, mapRect.right, gy, paint);
        }
        int minX = Math.max(0, (int) Math.floor((mapRect.left - dx) / size));
        int maxX = Math.min(255, (int) Math.ceil((mapRect.right - dx) / size));
        int minY = Math.max(0, (int) Math.floor((mapRect.top - dy) / size));
        int maxY = Math.min(255, (int) Math.ceil((mapRect.bottom - dy) / size));
        paint.setColor(0xFF416E99);
        for (int row = minY; row <= maxY; row++) {
            for (int tile = route.tiles.nextSetBit(row * 256 + minX);
                 tile >= 0 && tile <= row * 256 + maxX; tile = route.tiles.nextSetBit(tile + 1)) {
                float px = dx + (tile % 256) * size, py = dy + row * size;
                c.drawRect(px - size * 0.44f, py - size * 0.44f, px + size * 0.44f, py + size * 0.44f, paint);
            }
        }
        if (shown == map) {
            float px = dx + tileX * size, py = dy + tileY * size, radius = Math.max(12 * u, size * 0.35f);
            c.save();
            c.rotate(90 * facing, px, py);
            Path arrow = new Path();
            arrow.moveTo(px, py - radius);
            arrow.lineTo(px + radius * 0.8f, py + radius);
            arrow.lineTo(px, py + radius * 0.6f);
            arrow.lineTo(px - radius * 0.8f, py + radius);
            arrow.close();
            paint.setColor(0xFFFFD987);
            c.drawPath(arrow, paint);
            c.restore();
        }
        label(c, "Drag to look around, pinch to zoom", mapRect.left + 12 * u, mapRect.bottom - 14 * u, 22 * u, LABEL,
                Paint.Align.LEFT, regular);
        c.restore();
    }

    private float tileSize() {
        return 32 * unit * zoom;
    }

    private void changeZoom(float factor, float x, float y) {
        if (mapRect.isEmpty()) return;
        float before = tileSize();
        zoom = Math.max(0.45f, Math.min(4f, factor * zoom));
        centerX += (x - mapRect.centerX()) * (1 / before - 1 / tileSize());
        centerY += (y - mapRect.centerY()) * (1 / before - 1 / tileSize());
        follow = false;
        invalidate();
    }

    private void recenter() {
        inspectedMap = -1;
        centerX = tileX;
        centerY = tileY;
        follow = true;
        invalidate();
    }

    // ---- shapes and text ----------------------------------------------------------------------

    private void window(Canvas c, RectF r, float u, boolean lit) {
        float rad = 12 * u;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, lit ? PRESSED : WIN_TOP, WIN_BOTTOM, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth((lit ? 3 : 2) * u);
        paint.setColor(FRAME);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStrokeWidth(u);
        paint.setColor(FRAME_DARK);
        RectF in = new RectF(r.left + 5 * u, r.top + 5 * u, r.right - 5 * u, r.bottom - 5 * u);
        c.drawRoundRect(in, rad * 0.7f, rad * 0.7f, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void tabShape(Canvas c, RectF r, boolean selected, boolean hot, float u) {
        float rad = 12 * u;
        paint.setStyle(Paint.Style.FILL);
        if (selected) paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, GOLD_A, GOLD_B, Shader.TileMode.CLAMP));
        else paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, hot ? PRESSED : WIN_TOP, WIN_BOTTOM, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * u);
        paint.setColor(selected ? 0xFFF8E6A8 : FRAME);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void deckButton(Canvas c, RectF r, boolean on, boolean hot, float u) {
        float rad = 12 * u;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, hot ? PRESSED : on ? 0xFF4A4A78 : WIN_TOP,
                on ? 0xFF1E1A3C : WIN_BOTTOM, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth((on ? 3 : 2) * u);
        paint.setColor(on ? GOLD : FRAME);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Small line icons for the command deck. */
    private void deckIcon(Canvas c, int cmd, float cx, float cy, int color, float u) {
        paint.setShader(null);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(4 * u);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float s = 18 * u;
        switch (cmd) {
            case CMD_MENU:
                for (int i = -1; i <= 1; i++) c.drawLine(cx - s, cy + i * s * 0.6f, cx + s, cy + i * s * 0.6f, paint);
                break;
            case CMD_SAVE: {
                RectF r = new RectF(cx - s, cy - s, cx + s, cy + s);
                c.drawRoundRect(r, 4 * u, 4 * u, paint);
                c.drawRect(cx - s * 0.5f, cy - s, cx + s * 0.4f, cy - s * 0.35f, paint);
                c.drawRect(cx - s * 0.6f, cy + s * 0.15f, cx + s * 0.6f, cy + s, paint);
                break;
            }
            case CMD_LOAD: {
                Path p = new Path();
                p.moveTo(cx - s, cy + s * 0.8f);
                p.lineTo(cx - s, cy - s * 0.8f);
                p.lineTo(cx - s * 0.3f, cy - s * 0.8f);
                p.lineTo(cx - s * 0.1f, cy - s * 0.5f);
                p.lineTo(cx + s, cy - s * 0.5f);
                p.lineTo(cx + s, cy + s * 0.8f);
                p.close();
                c.drawPath(p, paint);
                break;
            }
            case CMD_SPEED: {
                paint.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 2; i++) {
                    float x0 = cx - s + i * s;
                    Path p = new Path();
                    p.moveTo(x0, cy - s * 0.7f);
                    p.lineTo(x0 + s, cy);
                    p.lineTo(x0, cy + s * 0.7f);
                    p.close();
                    c.drawPath(p, paint);
                }
                break;
            }
            case CMD_BATTLES: {
                Path p = new Path();
                p.moveTo(cx, cy - s);
                p.lineTo(cx + s * 0.9f, cy - s * 0.6f);
                p.lineTo(cx + s * 0.75f, cy + s * 0.3f);
                p.lineTo(cx, cy + s);
                p.lineTo(cx - s * 0.75f, cy + s * 0.3f);
                p.lineTo(cx - s * 0.9f, cy - s * 0.6f);
                p.close();
                c.drawPath(p, paint);
                break;
            }
            case CMD_AUTO: {
                c.drawCircle(cx, cy, s, paint);
                paint.setStyle(Paint.Style.FILL);
                Path p = new Path();
                p.moveTo(cx - s * 0.28f, cy - s * 0.5f);
                p.lineTo(cx + s * 0.55f, cy);
                p.lineTo(cx - s * 0.28f, cy + s * 0.5f);
                p.close();
                c.drawPath(p, paint);
                break;
            }
        }
        paint.setStyle(Paint.Style.FILL);
    }

    /** The journal: a closed book. */
    private void drawBook(Canvas c, RectF b, boolean hot, float u) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(hot ? 0xFFFFF4D0 : 0xFFF4EBD0);
        c.drawRoundRect(b, 6 * u, 6 * u, paint);
        paint.setColor(0xFF8A5A2A);
        c.drawRect(b.left, b.top, b.left + 10 * u, b.bottom, paint);
        paint.setColor(0xFF6A7AB0);
        for (int i = 1; i <= 3; i++) {
            float y = b.top + i * b.height() / 4.5f + 4 * u;
            c.drawRect(b.left + 18 * u, y, b.right - 10 * u, y + 3 * u, paint);
        }
    }

    private void label(Canvas c, String s, float x, float y, float size, int color, Paint.Align align, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        text.setTextAlign(align);
        if (color != GOLD_INK) {
            text.setColor(0x90000000);
            c.drawText(s, x + size * 0.04f, y + size * 0.04f, text);
        }
        text.setColor(color);
        c.drawText(s, x, y, text);
    }

    private float fit(String s, float width, float size, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        float w = text.measureText(s);
        return w <= width ? size : size * width / w;
    }

    private String ellipsize(String s, float width, float size, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        if (width <= 0 || text.measureText(s) <= width) return s;
        String dots = "…";
        int n = s.length();
        while (n > 0 && text.measureText(s.substring(0, n) + dots) > width) n--;
        return s.substring(0, n) + dots;
    }

    private void empty(Canvas c, RectF r, String message, float u) {
        label(c, message, r.centerX(), r.centerY(), 28 * u, DIM, Paint.Align.CENTER, regular);
    }

    private void rowLine(Canvas c, float left, float right, float y, float u) {
        paint.setShader(null);
        paint.setColor(ROW_LINE);
        c.drawRect(left, y - u, right, y + u, paint);
    }

    private static String statusTags(int st1, boolean ko) {
        if (ko) return "KO";
        StringBuilder s = new StringBuilder();
        String[] names = {"Blind", "Zombie", "Poison", "Magitek", "Clear", "Imp", "Stone"};
        for (int i = 0; i < names.length; i++) {
            if ((st1 & (1 << i)) == 0) continue;
            if (s.length() > 0) s.append(" · ");
            s.append(names[i]);
        }
        return s.toString();
    }

    private void bar(Canvas c, float x, float y, float w, float h, double f, int color) {
        f = Math.max(0, Math.min(1, f));
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BAR_BACK);
        c.drawRoundRect(new RectF(x, y, x + w, y + h), h / 2, h / 2, paint);
        if (f > 0) {
            paint.setColor(color);
            c.drawRoundRect(new RectF(x, y, x + (float) (w * f), y + h), h / 2, h / 2, paint);
        }
    }

    // ---- touch --------------------------------------------------------------------------------

    private Hit hitAt(float x, float y) {
        for (int i = hits.size() - 1; i >= 0; i--) if (hits.get(i).rect.contains(x, y)) return hits.get(i);
        return null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int i = e.getActionIndex();
        if (mapGesture) pinch.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downX = lastX = e.getX(i);
                downY = lastY = e.getY(i);
                dragged = false;
                mapGesture = mapRect.contains(downX, downY);
                listGesture = listRect.contains(downX, downY);
                if (mapGesture) pinch.onTouchEvent(e);
                pressed = mapGesture ? null : hitAt(downX, downY);
                if (pressed != null) invalidate();
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN:
                dragged = true;
                pressed = null;
                return true;
            case MotionEvent.ACTION_UP: {
                Hit h = pressed;
                pressed = null;
                if (!dragged && h != null && h.rect.contains(e.getX(i), e.getY(i))) {
                    if (h.feedback) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    h.run.run();
                    performClick();
                }
                mapGesture = listGesture = false;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int remaining = i == 0 ? 1 : 0;
                lastX = e.getX(remaining);
                lastY = e.getY(remaining);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float x = e.getX(), y = e.getY();
                if (!dragged && Math.hypot(x - downX, y - downY) > touchSlop) {
                    dragged = true;
                    if (pressed != null) {
                        pressed = null;
                        invalidate();
                    }
                }
                if (dragged && e.getPointerCount() == 1 && !pinch.isInProgress()) {
                    if (mapGesture) {
                        follow = false;
                        centerX = Math.max(0, Math.min(255, centerX - (x - lastX) / tileSize()));
                        centerY = Math.max(0, Math.min(255, centerY - (y - lastY) / tileSize()));
                        invalidate();
                    } else if (listGesture) {
                        scroll = Math.max(0, scroll - y + lastY);
                        invalidate();
                    }
                }
                lastX = x;
                lastY = y;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                mapGesture = listGesture = false;
                pressed = null;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }
}
