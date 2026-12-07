package com.ff6recomp;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads one file out of the game's main.obb, the "XBB\1" container FF6 (2015) keeps its data in,
 * the same way FF6.exe does (tools/ff6_obb.py documents the format): the entry is found by the
 * hash of its name, and its bytes are XORed with the game's keystream. Used to build mod data from
 * the player's own files (the patched obb/misc/rom.bin.gz); nothing is written back.
 */
final class ObbReader implements Closeable {
    private static final int MUL = 0x012FCF0A, ADD = 0x00BA53A7, SEED0 = 0x0060BDCB;

    private final RandomAccessFile f;
    private final int seed;
    private final int[] offset, size;
    private final Map<Integer, Integer> lookup = new HashMap<>();

    ObbReader(File obb) throws IOException {
        f = new RandomAccessFile(obb, "r");
        byte[] hdr = new byte[0x20];
        f.readFully(hdr);
        if (hdr[0] != 'X' || hdr[1] != 'B' || hdr[2] != 'B' || hdr[3] != 1) throw new IOException(obb + ": not an XBB container");
        ByteBuffer h = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        int count = h.getInt(4);
        seed = h.getInt(12);
        byte[] raw = new byte[24 * count];
        f.readFully(raw);
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        offset = new int[count];
        size = new int[count];
        for (int i = 0; i < count; i++) {
            offset[i] = b.getInt(16 * i);
            size[i] = b.getInt(16 * i + 4);
        }
        for (int i = 0; i < count; i++)
            lookup.put(b.getInt(16 * count + 8 * i), b.getInt(16 * count + 8 * i + 4));
    }

    /** FF6.exe 0x0055EE40, over the name's signed chars. */
    static int nameHash(String name, int seed) {
        int h = 0, acc = 0, rot = seed;
        for (byte ch : name.getBytes(StandardCharsets.UTF_8)) {
            int c = ch;                                         // movsx
            acc += c;
            int k = acc & 31;
            rot = Integer.rotateLeft(rot, c & 31);
            int cnt = (32 - k) & 31;                            // sar al, cl: 8-bit, count & 31
            int sar = cnt < 8 ? (c >> cnt) : (c < 0 ? -1 : 0);
            h += (sar | (c << k)) + rot;
        }
        return h;
    }

    /** The decoded bytes of `name` (relative to obb/, e.g. "misc/rom.bin.gz"), or null. */
    byte[] read(String name) throws IOException {
        Integer i = lookup.get(nameHash(name, seed));
        if (i == null) return null;
        byte[] d = new byte[size[i]];
        f.seek(offset[i] & 0xFFFFFFFFL);
        f.readFully(d);
        decode(d);
        return d;
    }

    /** The decoded bytes of entry i, or null unless it holds exactly `bytes` (another release's main.obb). */
    byte[] read(int i, int bytes) throws IOException {
        if (i < 0 || i >= size.length || size[i] != bytes) return null;
        byte[] d = new byte[bytes];
        f.seek(offset[i] & 0xFFFFFFFFL);
        f.readFully(d);
        decode(d);
        return d;
    }

    /** FF6.exe 0x004400A0: the keystream over whole dwords, then the remaining bytes. */
    static void decode(byte[] d) {
        ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
        int s = SEED0, n4 = d.length / 4;
        for (int i = 0; i < n4; i++) {
            s = s * MUL + ADD;
            b.putInt(4 * i, b.getInt(4 * i) ^ s);
        }
        for (int i = 4 * n4; i < d.length; i++) {
            s = s * MUL + ADD;
            d[i] ^= (byte) (s >>> 24);
        }
    }

    @Override
    public void close() throws IOException {
        f.close();
    }
}
