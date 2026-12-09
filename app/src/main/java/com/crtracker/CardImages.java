package com.crtracker;

import android.graphics.Bitmap;

import java.util.concurrent.ConcurrentHashMap;

/** Pictures of spectator cards (cut from the Cards Played rows), by card id. */
final class CardImages {
    private static final ConcurrentHashMap<String, Bitmap> MAP = new ConcurrentHashMap<>();
    private CardImages() {}

    static Bitmap get(String id) { return id == null ? null : MAP.get(id); }
    static void put(String id, Bitmap b) { MAP.put(id, b); }
    static void clear() { MAP.clear(); }
    static int count() { return MAP.size(); }
}
