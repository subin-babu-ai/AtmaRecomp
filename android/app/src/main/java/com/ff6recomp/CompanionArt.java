package com.ff6recomp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Character portraits for the companion, read from the player's own game: a mod's copy when one
 * of the selected mods replaces it (the profile's overlay folders, highest priority first, as the
 * game itself looks them up), otherwise main.obb. Graphic g's portrait is
 * Graphic/Ui/Face_M/F_&lt;g&gt;000_M.png, the size the game's save screens use. Nothing ships with the app.
 */
final class CompanionArt {
    /** Some portraits occupy a corner of a larger transparent texture. */
    static final class Portrait {
        private final Bitmap bitmap;
        private final Rect artwork;

        private Portrait(Bitmap bitmap, Rect artwork) {
            this.bitmap = bitmap;
            this.artwork = artwork;
        }

        void draw(Canvas canvas, RectF frame, Paint paint) {
            float inset = 0.06f * Math.min(frame.width(), frame.height());
            float scale = Math.min((frame.width() - 2 * inset) / artwork.width(),
                    (frame.height() - 2 * inset) / artwork.height());
            if (scale <= 0) return;
            float halfWidth = artwork.width() * scale / 2;
            float halfHeight = artwork.height() * scale / 2;
            float x = frame.centerX(), y = frame.centerY();
            canvas.drawBitmap(bitmap, artwork, new RectF(x - halfWidth, y - halfHeight,
                    x + halfWidth, y + halfHeight), paint);
        }
    }

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final Map<Integer, Portrait> faces = new HashMap<>();
    private final Map<Integer, Portrait> monsters = new HashMap<>();   // by main.obb entry
    private final Set<Integer> requested = new HashSet<>();
    private final List<File> overlays = new ArrayList<>();
    private final File obb;

    CompanionArt(String gameDir, String profile) {
        obb = gameDir == null || gameDir.isEmpty() ? null : new File(gameDir, "main.obb");
        if (profile == null || profile.isEmpty()) return;
        try {
            for (String line : Files.readAllLines(new File(profile).toPath(), StandardCharsets.UTF_8)) {
                if (line.startsWith("overlay ")) overlays.add(new File(line.substring(8).trim()));
            }
        } catch (IOException ignored) {
            // the game's own portraits
        }
    }

    /** The portrait, or null while it loads (then done runs on the loader thread) or if there is none. */
    synchronized Portrait face(int gfx, Runnable done) {
        if (gfx < 0 || gfx > 0x13) return null;
        Portrait cached = faces.get(gfx);
        if (cached != null || !requested.add(gfx)) return cached;
        loader.execute(() -> {
            Bitmap bitmap = load(String.format(Locale.ROOT, "Graphic/Ui/Face_M/F_%02x000_M.png", gfx));
            Portrait loaded = visiblePortrait(bitmap);
            synchronized (this) {
                if (loaded != null) faces.put(gfx, loaded);
            }
            if (loaded != null) done.run();
        });
        return null;
    }

    /** A bestiary picture by main.obb entry (assets/guide_faces.tsv), like face(). Mods' copies are not
     *  looked up: the entry's name is not known, only its place in the Steam release's main.obb. */
    synchronized Portrait monster(int entry, int bytes, Runnable done) {
        Portrait cached = monsters.get(entry);
        if (cached != null || !requested.add(-1 - entry)) return cached;
        loader.execute(() -> {
            Bitmap bitmap = null;
            if (obb != null && obb.isFile()) {
                try (ObbReader r = new ObbReader(obb)) {
                    byte[] png = r.read(entry, bytes);
                    if (png != null) bitmap = BitmapFactory.decodeByteArray(png, 0, png.length);
                } catch (IOException | RuntimeException ignored) {
                    // no picture
                }
            }
            Portrait loaded = visiblePortrait(bitmap);
            synchronized (this) {
                if (loaded != null) monsters.put(entry, loaded);
            }
            if (loaded != null) done.run();
        });
        return null;
    }

    /** Measure the visible bounds once on the loader thread. */
    private static Portrait visiblePortrait(Bitmap bitmap) {
        if (bitmap == null) return null;
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        if (!bitmap.hasAlpha()) return new Portrait(bitmap, new Rect(0, 0, width, height));
        int left = width, top = height, right = 0, bottom = 0;
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1);
            for (int x = 0; x < width; x++) {
                if ((row[x] >>> 24) == 0) continue;
                left = Math.min(left, x);
                top = Math.min(top, y);
                right = Math.max(right, x + 1);
                bottom = y + 1;
            }
        }
        return right == 0 ? null : new Portrait(bitmap, new Rect(left, top, right, bottom));
    }

    private Bitmap load(String name) {
        try {
            for (File dir : overlays) {
                File f = new File(dir, "obb/" + name);
                if (f.isFile()) return BitmapFactory.decodeFile(f.getPath());
            }
            if (obb == null || !obb.isFile()) return null;
            try (ObbReader r = new ObbReader(obb)) {
                byte[] png = r.read(name);
                return png == null ? null : BitmapFactory.decodeByteArray(png, 0, png.length);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    void close() {
        loader.shutdownNow();
    }
}
