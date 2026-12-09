package com.crtracker.detect;

import com.crtracker.engine.CardDb;
import com.crtracker.engine.Match;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds things on screen by template matching (normalised cross-correlation).
 *
 * Two kinds of template:
 *  - Deploy icons (cards and abilities): when a card or ability is used while spectating,
 *    the game briefly shows its icon where it happened. These pop in, so we only search
 *    8x8 blocks of the screen that changed recently, which keeps it fast. The owner comes
 *    from the blue/red colour around the icon, or the side of the river as a fallback.
 *  - Match events (ids starting "event_"): match start, 2x/overtime/3x, match over. These
 *    may sit still on screen, so they're searched everywhere, a couple of times a second.
 *
 * Pure Java on ARGB int arrays so it can be unit-tested off the phone.
 */
public class TemplateDetector {

    public static final class Template {
        public final String id;
        public final boolean event;
        final int w, h;
        final float[] zeroMean;   // pixel - mean
        final float norm;         // sqrt(sum(zeroMean^2))
        final float mean, std;

        public Template(String id, int[] argb, int w, int h) {
            this.id = id;
            this.event = CardDb.isEvent(id);
            this.w = w;
            this.h = h;
            float[] g = gray(argb);
            float m = 0;
            for (float v : g) m += v;
            m /= g.length;
            zeroMean = new float[g.length];
            float ss = 0;
            for (int i = 0; i < g.length; i++) {
                zeroMean[i] = g[i] - m;
                ss += zeroMean[i] * zeroMean[i];
            }
            norm = (float) Math.sqrt(ss);
            mean = m;
            std = (float) Math.sqrt(ss / g.length);
        }
    }

    public static final class Detection {
        /** Card id, ability id ("ability_..."), or event id ("event_..."). */
        public final String cardId;
        /** Owner for cards/abilities; null for events. */
        public final Match.Side side;
        public final float score;
        public final int x, y;

        Detection(String cardId, Match.Side side, float score, int x, int y) {
            this.cardId = cardId;
            this.side = side;
            this.score = score;
            this.x = x;
            this.y = y;
        }

        public boolean isEvent() { return side == null; }

        @Override public String toString() {
            return (side == null ? "EVENT" : side.toString()) + " " + cardId + " "
                    + String.format("%.2f", score) + " @" + x + "," + y;
        }
    }

    // ---- settings -----------------------------------------------------------------------
    public float threshold = 0.80f;
    /** Only search for deploy icons between these fractions of the screen height. */
    public float arenaTop = 0.06f, arenaBottom = 0.80f;
    /** River position as a fraction of height; below it counts as Blue's side. */
    public float riverY = 0.44f;
    /** How long a changed block stays searchable (ms) — the icon pops in, then sits still. */
    public long changeMemoryMs = 900;
    /** Ignore the same card+side again within this window (ms). */
    public long debounceMs = 2500;
    /** Ignore the same event again within this window (ms). */
    public long eventDebounceMs = 15000;
    /** How often to look for match events (ms). */
    public long eventIntervalMs = 1000;
    /** Mean grey-level change for a block to count as changed. */
    public float blockChangeLevel = 14f;

    private static final int BLOCK = 8;

    private final List<Template> icons = new ArrayList<>();
    private final List<Template> events = new ArrayList<>();
    private float[] prevGray;
    private long[] blockChangedAt;
    private int fw, fh, bw, bh;
    private long lastEventScan = Long.MIN_VALUE / 2;
    private int eventScanCount = 0;
    private final Map<String, Long> lastHit = new HashMap<>();
    /** Where each event template was last found, to search there first. */
    private final Map<Template, int[]> eventLoc = new HashMap<>();

    public synchronized void setTemplates(List<Template> list) {
        icons.clear();
        events.clear();
        eventLoc.clear();
        for (Template t : list) (t.event ? events : icons).add(t);
    }

    public synchronized int templateCount() { return icons.size() + events.size(); }

    /** Processes one frame. Returns what newly appeared in it (usually nothing). */
    public synchronized List<Detection> process(int[] argb, int w, int h, long nowMs) {
        List<Detection> out = new ArrayList<>();
        float[] g = gray(argb);
        if (prevGray == null || w != fw || h != fh) {
            fw = w; fh = h;
            bw = (w + BLOCK - 1) / BLOCK;
            bh = (h + BLOCK - 1) / BLOCK;
            blockChangedAt = new long[bw * bh];
            java.util.Arrays.fill(blockChangedAt, Long.MIN_VALUE / 2);
            prevGray = g;
            return out;
        }
        int changedNow = markChangedBlocks(g, nowMs);
        prevGray = g;
        if (icons.isEmpty() && events.isEmpty()) return out;
        // Whole-screen change (menu, transition, screen-off): wait for it to settle.
        if (changedNow > bw * bh * 0.4) return out;

        double[][] ii = integrals(g, w, h);
        double[] sum = ii[0], sq = ii[1];

        if (!icons.isEmpty()) findIcons(argb, g, w, h, sum, sq, nowMs, out);
        if (!events.isEmpty() && nowMs - lastEventScan >= eventIntervalMs) {
            lastEventScan = nowMs;
            findEvents(g, w, h, sum, sq, nowMs, out);
        }
        return out;
    }

    // ---- deploy icons -------------------------------------------------------------------

    private void findIcons(int[] argb, float[] g, int w, int h, double[] sum, double[] sq,
                           long nowMs, List<Detection> out) {
        int y0 = (int) (arenaTop * h), y1 = (int) (arenaBottom * h);
        Map<String, Detection> best = new HashMap<>();
        for (Template t : icons) {
            if (t.norm < 1e-3f || t.w >= w || t.h >= h) continue;
            for (int y = Math.max(0, y0); y + t.h <= Math.min(h, y1); y++) {
                for (int x = 0; x + t.w <= w; x++) {
                    int cx = (x + t.w / 2) / BLOCK, cy = (y + t.h / 2) / BLOCK;
                    if (nowMs - blockChangedAt[cy * bw + cx] > changeMemoryMs) continue;
                    float score = ncc(t, g, w, sum, sq, x, y);
                    if (score < threshold) continue;
                    Detection prev = best.get(t.id);
                    if (prev == null || score > prev.score) {
                        best.put(t.id, new Detection(t.id, sideAt(argb, w, h, x, y, t.w, t.h), score, x, y));
                    }
                }
            }
        }
        // If two different templates matched the same spot, keep the stronger one.
        List<Detection> cands = new ArrayList<>(best.values());
        cands.sort((a, b) -> Float.compare(b.score, a.score));
        List<Detection> kept = new ArrayList<>();
        for (Detection d : cands) {
            boolean overlaps = false;
            for (Detection k : kept) {
                if (Math.abs(k.x - d.x) < 12 && Math.abs(k.y - d.y) < 12) { overlaps = true; break; }
            }
            if (overlaps) continue;
            kept.add(d);
            String key = d.side + ":" + d.cardId;
            Long last = lastHit.get(key);
            if (last != null && nowMs - last < debounceMs) continue;
            lastHit.put(key, nowMs);
            out.add(d);
        }
    }

    // ---- match events -------------------------------------------------------------------

    private void findEvents(float[] g, int w, int h, double[] sum, double[] sq, long nowMs,
                            List<Detection> out) {
        eventScanCount++;
        for (Template t : events) {
            if (t.norm < 1e-3f || t.w >= w || t.h >= h) continue;
            Long last = lastHit.get(t.id);
            if (last != null && nowMs - last < eventDebounceMs) continue;

            float bestScore = -1;
            int bx = 0, by = 0;
            int[] loc = eventLoc.get(t);
            if (loc != null) {   // look where it was last time first
                for (int y = Math.max(0, loc[1] - 12); y <= Math.min(h - t.h, loc[1] + 12); y++)
                    for (int x = Math.max(0, loc[0] - 12); x <= Math.min(w - t.w, loc[0] + 12); x++) {
                        float sc = ncc(t, g, w, sum, sq, x, y);
                        if (sc > bestScore) { bestScore = sc; bx = x; by = y; }
                    }
            }
            // Events appear in the same place every match, so once we know where, a full-screen
            // search is only needed now and then (in case the layout moved).
            boolean fullScan = loc == null || eventScanCount % 4 == 0;
            if (bestScore < threshold && fullScan) {
                // coarse search of the whole screen, then refine around the best spot
                for (int y = 0; y + t.h <= h; y += 3)
                    for (int x = 0; x + t.w <= w; x += 3) {
                        float sc = ncc(t, g, w, sum, sq, x, y);
                        if (sc > bestScore) { bestScore = sc; bx = x; by = y; }
                    }
                int cx = bx, cy = by;
                for (int y = Math.max(0, cy - 3); y <= Math.min(h - t.h, cy + 3); y++)
                    for (int x = Math.max(0, cx - 3); x <= Math.min(w - t.w, cx + 3); x++) {
                        float sc = ncc(t, g, w, sum, sq, x, y);
                        if (sc > bestScore) { bestScore = sc; bx = x; by = y; }
                    }
            }
            if (bestScore >= threshold) {
                eventLoc.put(t, new int[]{bx, by});
                // several templates can share one event id: debounce by id
                lastHit.put(t.id, nowMs);
                boolean dup = false;
                for (Detection d : out) if (d.cardId.equals(t.id)) dup = true;
                if (!dup) out.add(new Detection(t.id, null, bestScore, bx, by));
            }
        }
    }

    // ---- shared maths -------------------------------------------------------------------

    /** Correlation of template t with the window at (x, y), or -1 if clearly different. */
    private static float ncc(Template t, float[] g, int w, double[] sum, double[] sq, int x, int y) {
        int n = t.w * t.h;
        double s = rect(sum, w, x, y, t.w, t.h);
        double q = rect(sq, w, x, y, t.w, t.h);
        double var = q - s * s / n;
        if (var < 1e-3) return -1;
        // Cheap pre-filter: brightness and contrast must roughly match.
        double mean = s / n;
        if (Math.abs(mean - t.mean) > 28) return -1;
        double std = Math.sqrt(var / n);
        if (std < t.std * 0.6 || std > t.std * 1.6) return -1;
        float dot = 0;
        for (int ty = 0; ty < t.h; ty++) {
            int fo = (y + ty) * w + x, to = ty * t.w;
            for (int tx = 0; tx < t.w; tx++) dot += t.zeroMean[to + tx] * g[fo + tx];
        }
        return (float) (dot / (t.norm * Math.sqrt(var)));
    }

    private static double[][] integrals(float[] g, int w, int h) {
        double[] sum = new double[(w + 1) * (h + 1)];
        double[] sq = new double[(w + 1) * (h + 1)];
        for (int y = 0; y < h; y++) {
            double rs = 0, rq = 0;
            for (int x = 0; x < w; x++) {
                float v = g[y * w + x];
                rs += v; rq += v * v;
                int i = (y + 1) * (w + 1) + (x + 1);
                sum[i] = sum[i - (w + 1)] + rs;
                sq[i] = sq[i - (w + 1)] + rq;
            }
        }
        return new double[][]{sum, sq};
    }

    private int markChangedBlocks(float[] g, long nowMs) {
        int changed = 0;
        for (int by = 0; by < bh; by++) {
            for (int bx = 0; bx < bw; bx++) {
                float diff = 0;
                int cnt = 0;
                for (int y = by * BLOCK; y < Math.min(fh, (by + 1) * BLOCK); y++) {
                    for (int x = bx * BLOCK; x < Math.min(fw, (bx + 1) * BLOCK); x++) {
                        int i = y * fw + x;
                        diff += Math.abs(g[i] - prevGray[i]);
                        cnt++;
                    }
                }
                if (cnt > 0 && diff / cnt > blockChangeLevel) {
                    blockChangedAt[by * bw + bx] = nowMs;
                    changed++;
                }
            }
        }
        return changed;
    }

    /** Colour vote in a 3px ring around the match; falls back to river side. */
    private Match.Side sideAt(int[] argb, int w, int h, int x, int y, int tw, int th) {
        int blue = 0, red = 0;
        for (int yy = y - 3; yy < y + th + 3; yy++) {
            for (int xx = x - 3; xx < x + tw + 3; xx++) {
                boolean inside = xx >= x && xx < x + tw && yy >= y && yy < y + th;
                if (inside || xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                int c = argb[yy * w + xx];
                int r = (c >> 16) & 255, gg = (c >> 8) & 255, b = c & 255;
                if (b > r + 40 && b > gg) blue++;
                else if (r > b + 40 && r > gg + 20) red++;
            }
        }
        if (blue > red * 1.5 && blue > 6) return Match.Side.BLUE;
        if (red > blue * 1.5 && red > 6) return Match.Side.RED;
        return (y + th / 2f) / h > riverY ? Match.Side.BLUE : Match.Side.RED;
    }

    private static double rect(double[] ii, int w, int x, int y, int rw, int rh) {
        int W = w + 1;
        return ii[(y + rh) * W + (x + rw)] - ii[y * W + (x + rw)] - ii[(y + rh) * W + x] + ii[y * W + x];
    }

    static float[] gray(int[] argb) {
        float[] g = new float[argb.length];
        for (int i = 0; i < argb.length; i++) {
            int c = argb[i];
            g[i] = 0.299f * ((c >> 16) & 255) + 0.587f * ((c >> 8) & 255) + 0.114f * (c & 255);
        }
        return g;
    }
}
