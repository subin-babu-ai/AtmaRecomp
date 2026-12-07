package com.ff6recomp;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The Guide tab's checklist: the zones of https://ffvi-perfect-run.web.app/ (assets/guide.json,
 * from tools/prepare_guide.py) and what the player has ticked. Keys follow the site's own
 * ("e:" bestiary number, "m:" map dot, "t:zone:i" chest, "h:zone:i" hidden item).
 */
final class GuideData {
    static final int CHEST_GOAL = 214, HIDDEN_GOAL = 50;

    /** null when the APK was built without the guide's data. */
    final JSONArray zones;
    final int bestiaryTotal;
    private final SharedPreferences prefs;
    private final Set<String> checks;
    /** Bestiary number to {main.obb entry, bytes} of its picture (assets/guide_faces.tsv). */
    final java.util.Map<Integer, int[]> faces = new java.util.HashMap<>();

    private GuideData(JSONObject data, SharedPreferences prefs) {
        zones = data == null ? null : data.optJSONArray("zones");
        bestiaryTotal = data == null ? 0 : data.optInt("bestiaryTotal", 346);
        this.prefs = prefs;
        checks = new HashSet<>(prefs.getStringSet("checks", new HashSet<>()));
    }

    static GuideData load(Context c) {
        JSONObject data = null;
        try (InputStream in = c.getAssets().open("guide.json")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            data = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | org.json.JSONException ignored) {
            // the tab says how to add it
        }
        GuideData g = new GuideData(data, c.getSharedPreferences("ff6guide", Context.MODE_PRIVATE));
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                c.getAssets().open("guide_faces.tsv"), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                String[] f = line.split("\t");
                if (line.startsWith("#") || f.length < 3) continue;
                g.faces.put(Integer.parseInt(f[0]), new int[]{Integer.parseInt(f[1]), Integer.parseInt(f[2])});
            }
        } catch (IOException | NumberFormatException ignored) {
            // the bestiary without pictures
        }
        return g;
    }

    synchronized boolean on(String key) {
        return checks.contains(key);
    }

    synchronized void set(String key, boolean on) {
        if (on) checks.add(key);
        else checks.remove(key);
        prefs.edit().putStringSet("checks", new HashSet<>(checks)).apply();
    }

    /** All on if any is off, else all off. */
    synchronized void toggleAll(List<String> keys) {
        boolean all = true;
        for (String k : keys) all &= checks.contains(k);
        for (String k : keys) {
            if (all) checks.remove(k);
            else checks.add(k);
        }
        prefs.edit().putStringSet("checks", new HashSet<>(checks)).apply();
    }

    /** A zone's map dots as {id, label, note}; a plain mapDot is one dot keyed by the zone. */
    static List<String[]> dots(JSONObject z) {
        List<String[]> out = new ArrayList<>();
        JSONArray many = z.optJSONArray("mapDots");
        if (many != null && many.length() > 0) {
            for (int i = 0; i < many.length(); i++) {
                JSONObject d = many.optJSONObject(i);
                out.add(new String[]{d.optString("id"), d.optString("label", z.optString("name")), d.optString("note", "")});
            }
        } else if (z.optBoolean("mapDot")) {
            out.add(new String[]{z.optString("id"), z.optString("name"), ""});
        }
        return out;
    }

    static List<String> keys(JSONObject z, String kind) {
        List<String> out = new ArrayList<>();
        String id = z.optString("id");
        switch (kind) {
            case "e": {
                JSONArray a = z.optJSONArray("enemies");
                for (int i = 0; a != null && i < a.length(); i++) out.add("e:" + a.optJSONObject(i).optInt("n"));
                break;
            }
            case "m":
                for (String[] d : dots(z)) out.add("m:" + d[0]);
                break;
            default: {                                   // "t" chests, "h" hidden items
                JSONArray a = z.optJSONArray(kind.equals("t") ? "chests" : "hidden");
                for (int i = 0; a != null && i < a.length(); i++) out.add(kind + ":" + id + ":" + i);
            }
        }
        return out;
    }

    /** {ticked, total} of a list of keys. */
    synchronized int[] count(List<String> keys) {
        int n = 0;
        for (String k : keys) if (checks.contains(k)) n++;
        return new int[]{n, keys.size()};
    }

    int[] zoneDone(JSONObject z) {
        List<String> all = new ArrayList<>();
        for (String kind : new String[]{"e", "m", "t", "h"}) all.addAll(keys(z, kind));
        return count(all);
    }

    /** Words too common in place names to tell two places apart. */
    private static final Set<String> COMMON = new HashSet<>(java.util.Arrays.asList("the", "castle", "cave", "house",
            "tower", "world", "room", "river", "falls", "island", "mansion", "stable", "cabin", "first", "visit", "open",
            "balance", "ruin", "overworld", "terrain", "imperial", "capital", "post", "for", "and", "engine", "to", "on",
            "of", "mt", "mount", "mountain", "dragon"));
    /** The game's names for places the guide calls otherwise (FF6.exe's English place names). */
    private static final String[][] ALIASES = {{"Dreamscape", "Cyan's Dream"}, {"Crumbling House", "Collapsing House"},
            {"Crescent Mountain Cave", "Mooncrescent Cave"}, {"Imperial Palace", "Vector"}};

    /** A name's words: lower case, apostrophes dropped, a plural's s too ("Cultists'" is "cultist"). */
    static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        for (String w : s.toLowerCase(java.util.Locale.ROOT).replace("'", "").replace("’", "").split("[^a-z0-9]+")) {
            if (w.isEmpty()) continue;
            out.add(w.length() > 4 && w.endsWith("s") ? w.substring(0, w.length() - 1) : w);
        }
        return out;
    }

    /** How well a place's name fits one of a zone's names: 100 the same, 10 a shared telling word, 0 none. */
    static int fit(String place, String name) {
        List<String> a = words(place), b = words(name);
        if (a.isEmpty()) return 0;
        if (a.equals(b)) return 100;
        int n = 0;
        for (String w : a) if (!COMMON.contains(w) && b.contains(w)) n += 10;
        return n;
    }

    /** The zone for where the party is: zones whose name or map dots fit the place, in the world last
     *  seen (null: either), the earliest unfinished first, then the closest fit. -1 when none fits. */
    int zoneFor(String place, String world) {
        for (String[] a : ALIASES) if (place.startsWith(a[0])) place = a[1];
        int best = -1;
        long bestRank = Long.MIN_VALUE;
        for (int i = 0; zones != null && i < zones.length(); i++) {
            JSONObject z = zones.optJSONObject(i);
            if (world != null && !world.equals(z.optString("world"))) continue;
            int score = fit(place, z.optString("name"));
            for (String[] d : dots(z)) score = Math.max(score, fit(place, d[1]));
            if (score == 0) continue;
            int[] done = zoneDone(z);
            boolean open = done[1] == 0 || done[0] < done[1];
            long rank = (open ? 1L << 40 : 0) + ((long) score << 16) - i;
            if (rank > bestRank) {
                bestRank = rank;
                best = i;
            }
        }
        return best;
    }

    /** Bestiary, chests, hidden items and map dots across the game, as {ticked, total}. */
    int[][] progress() {
        List<List<String>> by = new ArrayList<>();
        String[] kinds = {"e", "t", "h", "m"};
        for (int k = 0; k < kinds.length; k++) by.add(new ArrayList<>());
        for (int i = 0; zones != null && i < zones.length(); i++)
            for (int k = 0; k < kinds.length; k++) by.get(k).addAll(keys(zones.optJSONObject(i), kinds[k]));
        int[][] out = new int[4][];
        for (int k = 0; k < kinds.length; k++) out[k] = count(by.get(k));
        out[0][1] = bestiaryTotal;
        return out;
    }
}
