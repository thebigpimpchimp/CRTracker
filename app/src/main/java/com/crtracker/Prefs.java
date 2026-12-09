package com.crtracker;

import android.content.Context;
import android.content.SharedPreferences;

import com.crtracker.detect.TemplateDetector;

/** Small wrapper around SharedPreferences for the screen-reading settings. */
public final class Prefs {
    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences("crtracker", Context.MODE_PRIVATE);
    }

    public float threshold()     { return sp.getFloat("threshold", 0.80f); }
    public int captureWidth()    { return sp.getInt("captureWidth", 270); }
    public float templateScale() { return sp.getFloat("templateScale", 1.0f); }
    public float riverY()        { return sp.getFloat("riverY", 0.44f); }
    public float arenaTop()      { return sp.getFloat("arenaTop", 0.06f); }
    public float arenaBottom()   { return sp.getFloat("arenaBottom", 0.80f); }
    public int captureFps()      { return sp.getInt("captureFps", 6); }

    public void save(float threshold, int captureWidth, float templateScale, float riverY,
                     float arenaTop, float arenaBottom, int fps) {
        sp.edit()
                .putFloat("threshold", threshold)
                .putInt("captureWidth", captureWidth)
                .putFloat("templateScale", templateScale)
                .putFloat("riverY", riverY)
                .putFloat("arenaTop", arenaTop)
                .putFloat("arenaBottom", arenaBottom)
                .putInt("captureFps", fps)
                .apply();
    }

    /** User's cost changes, e.g. "hog_rider=5, ability_hero_valkyrie=2". */
    public String costOverrides() { return sp.getString("costOverrides", ""); }

    /** Saves and applies cost changes; returns the parts that couldn't be understood. */
    public java.util.List<String> setCostOverrides(String text) {
        sp.edit().putString("costOverrides", text).apply();
        return com.crtracker.engine.CardDb.applyOverrides(text);
    }

    public void applyCostOverrides() {
        com.crtracker.engine.CardDb.applyOverrides(costOverrides());
    }

    public void applyTo(TemplateDetector d) {
        d.threshold = threshold();
        d.riverY = riverY();
        d.arenaTop = arenaTop();
        d.arenaBottom = arenaBottom();
    }
}
