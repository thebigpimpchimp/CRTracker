package com.crtracker.detect;

import com.crtracker.engine.Match;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds card "deploy" icons on screen by template matching.
 *
 * When a card is deployed while spectating, the game briefly shows that card's icon at the
 * spot where it was placed. You give this detector small crops of those icons (from your own
 * screenshots, one PNG per card). Each frame it:
 *   1. marks 8x8 blocks of the screen that changed recently (new things appearing),
 *   2. slides every template over only those areas, scoring normalised cross-correlation,
 *   3. reports matches above the threshold, with the owner decided by the colour around the
 *      icon (blue vs red), or by which side of the river it is on if the colour is unclear.
 *
 * Pure Java on ARGB int arrays so it can be unit-tested off the phone.
 */
public class TemplateDetector {

    public static final class Template {
        public final String cardId;
        final int w, h;
        final float[] zeroMean;   // pixel - mean
        final float norm;         // sqrt(sum(zeroMean^2))
        final float mean, std;

        public Template(String cardId, int[] argb, int w, int h) {
            this.cardId = cardId;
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
        public final String cardId;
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

        @Override public String toString() {
            return side + " " + cardId + " " + String.format("%.2f", score) + " @" + x + "," + y;
        }
    }

    // ---- settings -----------------------------------------------------------------------
    public float threshold = 0.80f;
    /** Only search between these fractions of the screen height (skips the HUD/hand bar). */
    public float arenaTop = 0.06f, arenaBottom = 0.80f;
    /** River position as a fraction of height; below it counts as Blue's side. */
    public float riverY = 0.44f;
    /** How long a changed block stays searchable (ms) — the icon pops in, then sits still. */
    public long changeMemoryMs = 900;
    /** Ignore the same card+side again within this window (ms). */
    public long debounceMs = 2500;
    /** Mean grey-level change for a block to count as changed. */
    public float blockChangeLevel = 14f;

    private static final int BLOCK = 8;

    private final List<Template> templates = new ArrayList<>();
    private float[] prevGray;
    private long[] blockChangedAt;
    private int fw, fh, bw, bh;
    private final java.util.Map<String, Long> lastHit = new java.util.HashMap<>();

    public void setTemplates(List<Template> list) {
        templates.clear();
        templates.addAll(list);
    }

    public int templateCount() { return templates.size(); }

    /** Processes one frame. Returns new deploys seen in it (usually 0 or 1). */
    public List<Detection> process(int[] argb, int w, int h, long nowMs) {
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
        if (templates.isEmpty()) return out;
        // Whole-screen change (menu, transition, screen-off): not a deploy, and slow to search.
        if (changedNow > bw * bh * 0.4) return out;

        // integral images for fast window mean / variance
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

        int y0 = (int) (arenaTop * h), y1 = (int) (arenaBottom * h);
        // best match per card this frame
        java.util.Map<String, Detection> best = new java.util.HashMap<>();

        for (Template t : templates) {
            if (t.norm < 1e-3f || t.w >= w || t.h >= h) continue;
            int n = t.w * t.h;
            for (int y = Math.max(0, y0); y + t.h <= Math.min(h, y1); y++) {
                for (int x = 0; x + t.w <= w; x++) {
                    int cx = (x + t.w / 2) / BLOCK, cy = (y + t.h / 2) / BLOCK;
                    if (nowMs - blockChangedAt[cy * bw + cx] > changeMemoryMs) continue;
                    double s = rect(sum, w, x, y, t.w, t.h);
                    double q = rect(sq, w, x, y, t.w, t.h);
                    double var = q - s * s / n;
                    if (var < 1e-3) continue;
                    // Cheap pre-filter: brightness and contrast must roughly match the icon.
                    double mean = s / n;
                    if (Math.abs(mean - t.mean) > 28) continue;
                    double std = Math.sqrt(var / n);
                    if (std < t.std * 0.6 || std > t.std * 1.6) continue;
                    float dot = 0;
                    for (int ty = 0; ty < t.h; ty++) {
                        int fo = (y + ty) * w + x, to = ty * t.w;
                        for (int tx = 0; tx < t.w; tx++) dot += t.zeroMean[to + tx] * g[fo + tx];
                    }
                    float score = (float) (dot / (t.norm * Math.sqrt(var)));
                    if (score < threshold) continue;
                    Detection prev = best.get(t.cardId);
                    if (prev == null || score > prev.score) {
                        best.put(t.cardId, new Detection(t.cardId,
                                sideAt(argb, w, h, x, y, t.w, t.h), score, x, y));
                    }
                }
            }
        }

        // If two different cards matched the same spot, keep the stronger one.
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
        return out;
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
