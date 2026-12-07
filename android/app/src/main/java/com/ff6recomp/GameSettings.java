package com.ff6recomp;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/**
 * The launcher's settings that the game reads when it starts: their keys (the same for the
 * preference and the intent extra), choices and defaults. The Settings page (MainActivity) shows
 * them, PlayJob passes them, GameActivity applies them (some as FF6_* variables for the native
 * side). A change takes effect the next time the game starts.
 */
final class GameSettings {
    private GameSettings() {}

    /** A setting with a fixed list of values: what each is called, and a line about it. */
    static final class Choice {
        final String key;
        final int[] values;
        final String[] labels, details;
        final int fallback;

        Choice(String key, int fallback, int[] values, String[] labels, String[] details) {
            this.key = key;
            this.fallback = fallback;
            this.values = values;
            this.labels = labels;
            this.details = details;
        }

        int get(SharedPreferences p) {
            int v = p.getInt(key, fallback);
            return index(v) >= 0 ? v : fallback;
        }

        int index(int value) {
            for (int i = 0; i < values.length; i++) if (values[i] == value) return i;
            return -1;
        }

        String label(SharedPreferences p) {
            return labels[index(get(p))];
        }
    }

    // ---- display ----------------------------------------------------------------------------------

    /** Percent of the picture's size on screen the game draws at; the display scales it up. */
    static final Choice RESOLUTION = new Choice("render_scale", 100, new int[] {50, 67, 75, 85, 100},
            new String[] {"Lowest", "Low", "Medium", "High", "Full"},
            new String[] {"Coolest and longest battery", "", "", "", "Sharpest picture"});

    static final String SHOW_FPS = "show_fps";

    /** Minutes without input before the screens may turn off while the game runs; 0 never. */
    static final Choice SCREEN_OFF = new Choice("idle_minutes", 3, new int[] {3, 10, 30, 0},
            new String[] {"After 3 minutes idle", "After 10 minutes idle", "After 30 minutes idle", "Never while playing"},
            new String[] {"Then the system's own screen timeout applies", "", "",
                    "The screens stay on until you leave the game"});

    // ---- controls ---------------------------------------------------------------------------------

    static final Choice TOUCH_SIZE = new Choice("touch_size", 100, new int[] {85, 100, 120},
            new String[] {"Small", "Medium", "Large"},
            new String[] {"Covers less of the picture", "", "Easier to hit"});

    /** Percent of the controls' usual opacity (they are see-through only over the picture). */
    static final Choice TOUCH_OPACITY = new Choice("touch_opacity", 100, new int[] {45, 100, 150},
            new String[] {"Faint", "Medium", "Solid"},
            new String[] {"See the game through them", "", "Easiest to see"});

    static final String TOUCH_HAPTICS = "touch_haptics";

    // ---- gameplay ---------------------------------------------------------------------------------

    /** The battle speed a session starts with (R3 and the second screen change it while playing). */
    static final Choice BATTLE_SPEED = new Choice("battle_speed", 1, new int[] {1, 2, 3, 4},
            new String[] {"1×", "2×", "3×", "4×"},
            new String[] {"As the game plays", "", "", "Fastest"});

    /** Times the experience battles give (FF6_EXP). */
    static final Choice EXP = new Choice("exp_multiplier", 1, new int[] {1, 2, 5, 10},
            new String[] {"1×", "2×", "5×", "10×"},
            new String[] {"As the game gives it", "", "", "Quickest levels"});

    /** Minutes of play between autosaves; 0 off. The old setting was a switch (GameActivity.EXTRA_AUTOSAVE). */
    static final Choice AUTOSAVE = new Choice("autosave_minutes", 1, new int[] {1, 5, 10, 0},
            new String[] {"Every minute", "Every 5 minutes", "Every 10 minutes", "Off"},
            new String[] {"Also when you leave the game", "", "", "Only the game's own saves"});

    static int autosaveMinutes(SharedPreferences p) {
        if (p.contains(AUTOSAVE.key)) return AUTOSAVE.get(p);
        return p.getBoolean(GameActivity.EXTRA_AUTOSAVE, true) ? 1 : 0;
    }

    // ---- sound ------------------------------------------------------------------------------------

    static final Choice VOLUME = new Choice("volume", 100, new int[] {20, 40, 60, 80, 100},
            new String[] {"20%", "40%", "60%", "80%", "100%"},
            new String[] {"", "", "", "", "As the game mixes it"});

    // ---- to the game ------------------------------------------------------------------------------

    static Intent putExtras(Intent game, SharedPreferences p) {
        return game.putExtra(RESOLUTION.key, RESOLUTION.get(p))
                .putExtra(SHOW_FPS, p.getBoolean(SHOW_FPS, false))
                .putExtra(SCREEN_OFF.key, SCREEN_OFF.get(p))
                .putExtra(TOUCH_SIZE.key, TOUCH_SIZE.get(p))
                .putExtra(TOUCH_OPACITY.key, TOUCH_OPACITY.get(p))
                .putExtra(TOUCH_HAPTICS, p.getBoolean(TOUCH_HAPTICS, true))
                .putExtra(BATTLE_SPEED.key, BATTLE_SPEED.get(p))
                .putExtra(EXP.key, EXP.get(p))
                .putExtra(AUTOSAVE.key, autosaveMinutes(p))
                .putExtra(VOLUME.key, VOLUME.get(p));
    }

    // ---- from the game ----------------------------------------------------------------------------

    /** The in-game settings' changes, for the launcher: the game runs in its own process, whose
     *  SharedPreferences the launcher's would overwrite, so it leaves them in this file (key=value)
     *  and the launcher takes them when it comes back (takeFromGame). */
    private static final String FROM_GAME = "settings_from_game.properties";
    /** What the game may set: GameMenu's choices and the controller layout. */
    static final List<String> FROM_GAME_KEYS = Arrays.asList(BATTLE_SPEED.key, GameActivity.EXTRA_ENCOUNTERS,
            AUTOSAVE.key, VOLUME.key, SHOW_FPS, SCREEN_OFF.key, GameActivity.EXTRA_TOUCH_CONTROLS, TOUCH_SIZE.key,
            TOUCH_OPACITY.key, TOUCH_HAPTICS, GameActivity.EXTRA_COMPANION, PadMap.PREF);

    /** The game process: one more change, added to those the launcher has not taken yet. */
    static synchronized void keepFromGame(Context c, String key, String value) {
        File f = new File(c.getFilesDir(), FROM_GAME), temp = new File(c.getFilesDir(), FROM_GAME + ".tmp");
        Properties p = read(f);
        p.setProperty(key, value);
        try (FileOutputStream out = new FileOutputStream(temp)) {
            p.store(out, "the in-game settings, for the launcher");
            out.getFD().sync();
        } catch (IOException e) {
            return;
        }
        if (!temp.renameTo(f)) temp.delete();
    }

    /** The launcher: the game's changes into its preferences; true if there were any. */
    static boolean takeFromGame(Context c, SharedPreferences prefs) {
        File f = new File(c.getFilesDir(), FROM_GAME);
        if (!f.isFile()) return false;
        Properties p = read(f);
        f.delete();
        SharedPreferences.Editor e = prefs.edit();
        boolean any = false;
        for (String key : p.stringPropertyNames()) {
            if (!FROM_GAME_KEYS.contains(key)) continue;
            String v = p.getProperty(key, "").trim();
            if (key.equals(GameActivity.EXTRA_TOUCH_CONTROLS)) {
                if (!v.equals("0") && !v.equals("1") && !v.equals("auto")) continue;
                e.putString(key, v);
            } else if (key.equals(PadMap.PREF)) {
                e.putString(key, PadMap.parse(v).toString());
            } else if (key.equals(SHOW_FPS) || key.equals(TOUCH_HAPTICS) || key.equals(GameActivity.EXTRA_COMPANION)) {
                e.putBoolean(key, v.equals("1"));
            } else {
                try {
                    e.putInt(key, Integer.parseInt(v));
                } catch (NumberFormatException bad) {
                    continue;
                }
                if (key.equals(AUTOSAVE.key)) e.remove(GameActivity.EXTRA_AUTOSAVE);
            }
            any = true;
        }
        e.apply();
        return any;
    }

    private static Properties read(File f) {
        Properties p = new Properties();
        if (!f.isFile()) return p;
        try (FileInputStream in = new FileInputStream(f)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            p.clear();
        }
        return p;
    }

    /** Everything above back to its default (Settings' Restore default settings). */
    static void clear(SharedPreferences.Editor e) {
        for (Choice c : new Choice[] {RESOLUTION, SCREEN_OFF, TOUCH_SIZE, TOUCH_OPACITY, BATTLE_SPEED, EXP, AUTOSAVE, VOLUME})
            e.remove(c.key);
        e.remove(SHOW_FPS).remove(TOUCH_HAPTICS).remove(GameActivity.EXTRA_AUTOSAVE);
    }
}
