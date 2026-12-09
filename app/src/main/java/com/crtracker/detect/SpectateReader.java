package com.crtracker.detect;

import com.crtracker.engine.Match;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads Clash Royale's spectator "Cards Played" rows (one at the top for red, one at the
 * bottom for blue). No teaching needed:
 *
 *  - Rows are found by the white "Cards Played" text.
 *  - A card is played when its slot "pops" (grows for a moment) AND that player's
 *    Cards Played counter changes at the same time. First plays fill a new slot, repeats
 *    pop the existing slot, so the slot index identifies the card for the whole match.
 *  - Each card's elixir cost is read from the purple badge on it (digits learned from real
 *    footage), voting over several frames.
 *  - All slots empty again means a new match.
 *
 * Works on frames scaled to 296 px wide (the capture is set up that way), at ~6 frames/s.
 * Pure Java on ARGB arrays so it can be tested off the phone.
 */
public class SpectateReader {

    public static final int CANON_W = 296;
    public static final int SLOTS = 8;

    // ---- events ---------------------------------------------------------------------------

    public static final class Event {
        public enum Kind { NEW_MATCH, PLAY, COST, CARD_IMAGE }
        public final Kind kind;
        public final Match.Side side;
        public final int slot;
        public final int cost;
        /** NEW_MATCH: true if we joined a match already in progress. */
        public final boolean midMatch;
        /** CARD_IMAGE: ARGB crop of the card, imageW x imageH. */
        public final int[] image;
        public final int imageW, imageH;
        public final long timeMs;

        Event(Kind kind, Match.Side side, int slot, int cost, boolean midMatch,
              int[] image, int imageW, int imageH, long timeMs) {
            this.kind = kind; this.side = side; this.slot = slot; this.cost = cost;
            this.midMatch = midMatch; this.image = image; this.imageW = imageW;
            this.imageH = imageH; this.timeMs = timeMs;
        }

        @Override public String toString() {
            return kind + (side == null ? "" : " " + side) + (slot >= 0 ? " slot" + slot : "")
                    + (kind == Kind.COST ? " cost=" + cost : "")
                    + (kind == Kind.NEW_MATCH ? (midMatch ? " (mid-match)" : "") : "")
                    + " @" + timeMs;
        }
    }

    // ---- tuning (measured on real footage) --------------------------------------------------
    public float popLevel = 25f;           // mean grey change in a slot that counts as a pop
    public float counterLevel = 11f;       // mean grey change in the counter that counts
    public long slotCooldownMs = 2000;     // a slot can't be played twice this fast
    public long confirmBeforeMs = 600;     // counter may change up to this long before the pop
    public long confirmAfterMs = 400;      // ...or this long after
    public float labelMinScore = 0.70f;    // landmark match needed to trust a row
    public float digitMinSim = 0.55f;      // below this the cost is "unknown"

    // geometry relative to the top-left of the "Cards Played" text, in 296-wide pixels
    private static final class Geo {
        final int slotTop, slotBottom;              // pop area (incl. a bit above the card)
        final int cntTop, cntBottom, cntLeft, cntRight;
        final int badgeY;                           // expected badge centre (x is slot + 15)
        Geo(int st, int sb, int ct, int cb, int cl, int cr, int by) {
            slotTop = st; slotBottom = sb; cntTop = ct; cntBottom = cb; cntLeft = cl;
            cntRight = cr; badgeY = by;
        }
    }
    private static final Geo RED = new Geo(-15, 29, 19, 33, 7, 23, 24);
    private static final Geo BLUE = new Geo(3, 45, 19, 36, 6, 22, 42);
    private static int slotX(int i) { return 30 + 32 * i; }

    // ---- learned data -----------------------------------------------------------------------
    private final float[] label;          // landmark, min-channel
    private final int labelW, labelH;
    private final float labelMean, labelNorm;
    private final float[][] digitEx;      // normalised 9x9 examples
    private final int[] digitLab;

    // ---- per-row state ----------------------------------------------------------------------
    private final class Row {
        final Match.Side side;
        final Geo geo;
        boolean found;
        int lx, ly;
        long lastLocate = Long.MIN_VALUE / 2;
        final long[] slotLastPop = new long[SLOTS];
        final List<long[]> pendingPops = new ArrayList<>();   // {timeMs, slot}
        long lastCounterChange = Long.MIN_VALUE / 2;
        final boolean[] revealed = new boolean[SLOTS];
        final int[][] votes = new int[SLOTS][10];
        final int[] voteCount = new int[SLOTS];
        final int[] cost = new int[SLOTS];          // 0 = not known yet
        final boolean[] imageSent = new boolean[SLOTS];
        /** Small fingerprint of each revealed card, to notice when the match changes. */
        final float[][] signature = new float[SLOTS][];
        int revealedCount = -1;

        Row(Match.Side side, Geo geo) {
            this.side = side; this.geo = geo;
            java.util.Arrays.fill(slotLastPop, Long.MIN_VALUE / 2);
        }

        void clearMatch() {
            pendingPops.clear();
            java.util.Arrays.fill(slotLastPop, Long.MIN_VALUE / 2);
            java.util.Arrays.fill(revealed, false);
            for (int[] v : votes) java.util.Arrays.fill(v, 0);
            java.util.Arrays.fill(voteCount, 0);
            java.util.Arrays.fill(cost, 0);
            java.util.Arrays.fill(imageSent, false);
            java.util.Arrays.fill(signature, null);
            revealedCount = -1;
        }
    }

    private final Row red = new Row(Match.Side.RED, RED);
    private final Row blue = new Row(Match.Side.BLUE, BLUE);
    private float[] prevGray;
    private int fw, fh;
    private boolean everFound = false;
    private int emptyStreak = 0;
    /** When the rows disappeared (menus, results screen, a cut in a video), or 0. */
    private long lostSince = 0;
    private boolean refound = false;
    private int matchMaxRevealed = 0;
    private long lastRevealCheck = Long.MIN_VALUE / 2;

    public SpectateReader(InputStream labelAsset, InputStream digitsAsset) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(labelAsset, "UTF-8"));
        String[] wh = r.readLine().trim().split("\\s+");
        labelW = Integer.parseInt(wh[0]);
        labelH = Integer.parseInt(wh[1]);
        String[] vals = r.readLine().trim().split("\\s+");
        label = new float[labelW * labelH];
        float m = 0;
        for (int i = 0; i < label.length; i++) { label[i] = Float.parseFloat(vals[i]); m += label[i]; }
        m /= label.length;
        float ss = 0;
        for (int i = 0; i < label.length; i++) { label[i] -= m; ss += label[i] * label[i]; }
        labelMean = m;
        labelNorm = (float) Math.sqrt(ss);

        List<float[]> ex = new ArrayList<>();
        List<Integer> lab = new ArrayList<>();
        BufferedReader d = new BufferedReader(new InputStreamReader(digitsAsset, "UTF-8"));
        String line;
        while ((line = d.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            String[] p = line.split("\\s+");
            float[] v = new float[81];
            for (int i = 0; i < 81; i++) v[i] = Float.parseFloat(p[i + 1]);
            ex.add(normalise(v));
            lab.add(Integer.parseInt(p[0]));
        }
        digitEx = ex.toArray(new float[0][]);
        digitLab = new int[lab.size()];
        for (int i = 0; i < digitLab.length; i++) digitLab[i] = lab.get(i);
    }

    /** True once the rows have been seen (i.e. we're looking at a spectated match). */
    public boolean rowsFound() { return red.found && blue.found; }

    // If a phone draws the game's UI at a different size than the footage this was learned
    // from, the rows won't be found at 1:1. Then try other sizes until they are.
    private static final float[] SCALES = {1f, 0.9f, 1.1f, 0.8f, 1.2f, 0.72f, 1.32f};
    private int scaleIndex = 0;
    private long notFoundSince = 0;

    public float scale() { return SCALES[scaleIndex]; }

    /** Process one frame (ARGB, ideally 296 px wide). */
    public List<Event> process(int[] argbIn, int wIn, int hIn, long nowMs) {
        int[] argb = argbIn;
        int w = wIn, h = hIn;
        float sc = SCALES[scaleIndex];
        if (sc != 1f) {
            w = Math.round(wIn * sc);
            h = Math.round(hIn * sc);
            argb = resize(argbIn, wIn, hIn, w, h);
        }
        List<Event> out = processScaled(argb, w, h, nowMs);
        if (red.found && blue.found) {
            notFoundSince = 0;
        } else if (!everFound) {
            if (notFoundSince == 0) notFoundSince = nowMs;
            if (nowMs - notFoundSince > 4000) {       // try the next size
                scaleIndex = (scaleIndex + 1) % SCALES.length;
                notFoundSince = nowMs;
                prevGray = null;
                red.lastLocate = blue.lastLocate = Long.MIN_VALUE / 2;
            }
        }
        // card pictures are returned at the processed scale; that's fine for display
        return out;
    }

    private static int[] resize(int[] src, int sw, int sh, int dw, int dh) {
        int[] dst = new int[dw * dh];
        float fx = sw / (float) dw, fy = sh / (float) dh;
        for (int y = 0; y < dh; y++) {
            float syf = (y + 0.5f) * fy - 0.5f;
            int y0 = Math.max(0, Math.min(sh - 1, (int) Math.floor(syf)));
            int y1 = Math.min(sh - 1, y0 + 1);
            float ty = Math.max(0, Math.min(1, syf - y0));
            for (int x = 0; x < dw; x++) {
                float sxf = (x + 0.5f) * fx - 0.5f;
                int x0 = Math.max(0, Math.min(sw - 1, (int) Math.floor(sxf)));
                int x1 = Math.min(sw - 1, x0 + 1);
                float tx = Math.max(0, Math.min(1, sxf - x0));
                int a = src[y0 * sw + x0], b = src[y0 * sw + x1], c = src[y1 * sw + x0], d = src[y1 * sw + x1];
                int px = 0xFF000000;
                for (int sh2 = 16; sh2 >= 0; sh2 -= 8) {
                    float top = ((a >> sh2) & 255) * (1 - tx) + ((b >> sh2) & 255) * tx;
                    float bot = ((c >> sh2) & 255) * (1 - tx) + ((d >> sh2) & 255) * tx;
                    px |= (Math.round(top * (1 - ty) + bot * ty) & 255) << sh2;
                }
                dst[y * dw + x] = px;
            }
        }
        return dst;
    }

    private List<Event> processScaled(int[] argb, int w, int h, long nowMs) {
        List<Event> out = new ArrayList<>();
        float[] g = new float[w * h];
        float[] mn = new float[w * h];
        for (int i = 0; i < g.length; i++) {
            int c = argb[i];
            int r = (c >> 16) & 255, gg = (c >> 8) & 255, b = c & 255;
            g[i] = 0.299f * r + 0.587f * gg + 0.114f * b;
            mn[i] = Math.min(r, Math.min(gg, b));
        }
        if (w != fw || h != fh) { prevGray = null; fw = w; fh = h; }

        for (Row row : new Row[]{red, blue}) {
            if (!row.found ? nowMs - row.lastLocate > 1000 : nowMs - row.lastLocate > 3000) {
                locate(row, mn, w, h, nowMs);
            }
        }
        boolean bothFound = red.found && blue.found;
        if (!bothFound) {
            if (lostSince == 0) lostSince = nowMs;
        } else if (lostSince != 0) {
            if (nowMs - lostSince >= 3000) refound = true;
            lostSince = 0;
        }
        if (red.found && blue.found && prevGray != null) {
            for (Row row : new Row[]{red, blue}) watchRow(row, g, argb, w, h, nowMs, out);
        }
        if (red.found && blue.found && nowMs - lastRevealCheck >= 1000) {
            lastRevealCheck = nowMs;
            checkMatchState(argb, w, h, nowMs, out);
        }
        prevGray = g;
        return out;
    }

    // ---- finding the rows ------------------------------------------------------------------

    private void locate(Row row, float[] mn, int w, int h, long nowMs) {
        row.lastLocate = nowMs;
        // quick check where it was, else search the top or bottom 30% of the screen
        if (row.found && labelScore(mn, w, row.lx, row.ly) >= labelMinScore) return;
        int y0 = row.side == Match.Side.RED ? 0 : (int) (h * 0.7f);
        int y1 = row.side == Match.Side.RED ? (int) (h * 0.3f) : h;
        float best = -1;
        int bx = 0, by = 0;
        for (int y = y0; y + labelH <= y1; y++) {
            for (int x = 0; x + labelW <= Math.min(w, 80); x++) {
                float s = labelScore(mn, w, x, y);
                if (s > best) { best = s; bx = x; by = y; }
            }
        }
        boolean ok = best >= labelMinScore && bx + slotX(SLOTS - 1) + 30 <= w;
        if (ok && (!row.found || row.lx != bx || row.ly != by)) {
            row.lx = bx;
            row.ly = by;
        }
        row.found = ok;
    }

    private float labelScore(float[] mn, int w, int x, int y) {
        int n = labelW * labelH;
        float s = 0, ss = 0;
        for (int j = 0; j < labelH; j++) {
            int o = (y + j) * w + x;
            for (int i = 0; i < labelW; i++) { float v = mn[o + i]; s += v; ss += v * v; }
        }
        float var = ss - s * s / n;
        if (var < 1e-3f) return -1;
        float dot = 0;
        for (int j = 0; j < labelH; j++) {
            int o = (y + j) * w + x, lo = j * labelW;
            for (int i = 0; i < labelW; i++) dot += label[lo + i] * mn[o + i];
        }
        return (float) (dot / (labelNorm * Math.sqrt(var)));
    }

    // ---- plays -------------------------------------------------------------------------------

    private void watchRow(Row row, float[] g, int[] argb, int w, int h, long nowMs, List<Event> out) {
        Geo geo = row.geo;
        // counter
        float cd = meanAbsDiff(g, prevGray, w, h, row.lx + geo.cntLeft, row.ly + geo.cntTop,
                geo.cntRight - geo.cntLeft, geo.cntBottom - geo.cntTop);
        if (cd > counterLevel) row.lastCounterChange = nowMs;

        // slot pops: at most one per frame, the strongest
        int bestSlot = -1;
        float bestDiff = 0;
        for (int i = 0; i < SLOTS; i++) {
            float d = meanAbsDiff(g, prevGray, w, h, row.lx + slotX(i), row.ly + geo.slotTop,
                    30, geo.slotBottom - geo.slotTop);
            if (d > bestDiff) { bestDiff = d; bestSlot = i; }
        }
        if (bestSlot >= 0 && bestDiff > popLevel && nowMs - row.slotLastPop[bestSlot] > slotCooldownMs) {
            row.slotLastPop[bestSlot] = nowMs;
            row.pendingPops.add(new long[]{nowMs, bestSlot});
        }

        // confirm pending pops against the counter
        for (int k = row.pendingPops.size() - 1; k >= 0; k--) {
            long[] p = row.pendingPops.get(k);
            long dt = row.lastCounterChange - p[0];
            if (dt >= -confirmBeforeMs && dt <= confirmAfterMs) {
                row.pendingPops.remove(k);
                int slot = (int) p[1];
                out.add(new Event(Event.Kind.PLAY, row.side, slot, row.cost[slot], false, null, 0, 0, p[0]));
            } else if (nowMs - p[0] > confirmAfterMs) {
                row.pendingPops.remove(k);     // no counter change: not a card play
            }
        }

        // costs and pictures for revealed cards, read while the slot is calm
        for (int i = 0; i < SLOTS; i++) {
            if (row.cost[i] != 0 && row.imageSent[i]) continue;
            if (nowMs - row.slotLastPop[i] < 1500) continue;
            int[] c = findBadge(argb, w, h, row, i);
            if (c == null) continue;
            row.revealed[i] = true;
            if (row.cost[i] == 0) {
                float[] sim = new float[1];
                int d = readDigit(argb, w, h, c[0], c[1], sim);
                if (d > 0 && sim[0] >= digitMinSim) {
                    row.votes[i][d]++;
                    row.voteCount[i]++;
                }
                if (row.voteCount[i] >= 5) {
                    int bestD = 0;
                    for (int v = 1; v < 10; v++) if (row.votes[i][v] > row.votes[i][bestD]) bestD = v;
                    if (row.votes[i][bestD] >= 3) {
                        row.cost[i] = bestD;
                        out.add(new Event(Event.Kind.COST, row.side, i, bestD, false, null, 0, 0, nowMs));
                    } else if (row.voteCount[i] >= 12) {
                        // can't agree (a digit we never learned, e.g. 8 or 9): give up quietly
                        row.cost[i] = -1;
                        out.add(new Event(Event.Kind.COST, row.side, i, -1, false, null, 0, 0, nowMs));
                    }
                }
            }
            if (!row.imageSent[i]) {
                row.imageSent[i] = true;
                int x0 = row.lx + slotX(i), y0 = c[1] - 34;
                int iw = 30, ih = 40;
                if (y0 >= 0 && y0 + ih <= h && x0 + iw <= w) {
                    int[] img = new int[iw * ih];
                    for (int y = 0; y < ih; y++) System.arraycopy(argb, (y0 + y) * w + x0, img, y * iw, iw);
                    out.add(new Event(Event.Kind.CARD_IMAGE, row.side, i, 0, false, img, iw, ih, nowMs));
                }
            }
        }
    }

    /**
     * Works out when a new match begins:
     *  - the first time rows are seen (fresh if empty, mid-match if cards already showing),
     *  - both rows go back to all-empty,
     *  - fewer cards are revealed than before, or
     *  - the cards in the slots are different cards (the video/stream cut to another match).
     */
    private void checkMatchState(int[] argb, int w, int h, long nowMs, List<Event> out) {
        int total = 0, changed = 0, compared = 0;
        for (Row row : new Row[]{red, blue}) {
            for (int i = 0; i < SLOTS; i++) {
                if (findBadge(argb, w, h, row, i) == null) continue;
                total++;
                if (!refound || row.signature[i] == null) continue;
                float[] sig = signature(argb, w, h, row, i);
                if (sig == null) continue;
                compared++;
                if (dot(sig, row.signature[i]) < 0.6f) changed++;
            }
        }
        if (!everFound) {
            everFound = true;
            startNewMatch(total > 0, nowMs, out, argb, w, h);
            return;
        }
        // Rows came back after being gone a while: same match, or a different one?
        if (refound) {
            refound = false;
            boolean fewer = total < matchMaxRevealed - 3;
            boolean different = compared >= 2 && changed * 2 >= compared;
            if (fewer || different) {
                startNewMatch(total > 0, nowMs, out, argb, w, h);
                return;
            }
        }
        boolean hadCards = false;
        for (Row row : new Row[]{red, blue}) for (boolean b : row.revealed) hadCards |= b;
        if (total == 0) {
            emptyStreak++;
            if (hadCards && emptyStreak >= 2) startNewMatch(false, nowMs, out, argb, w, h);
            return;
        }
        emptyStreak = 0;
        matchMaxRevealed = Math.max(matchMaxRevealed, total);
        // keep a fingerprint of every revealed card (taken while it's calm)
        for (Row row : new Row[]{red, blue})
            for (int i = 0; i < SLOTS; i++)
                if (row.signature[i] == null && row.revealed[i] && nowMs - row.slotLastPop[i] > 2500)
                    row.signature[i] = signature(argb, w, h, row, i);
    }

    private void startNewMatch(boolean midMatch, long nowMs, List<Event> out, int[] argb, int w, int h) {
        red.clearMatch();
        blue.clearMatch();
        emptyStreak = 0;
        matchMaxRevealed = 0;
        // remember what's showing now so the next change can be spotted
        for (Row row : new Row[]{red, blue}) {
            int n = 0;
            for (int i = 0; i < SLOTS; i++) {
                if (findBadge(argb, w, h, row, i) == null) continue;
                n++;
                row.revealed[i] = true;
                row.signature[i] = signature(argb, w, h, row, i);
            }
            row.revealedCount = n;
            matchMaxRevealed += n;
        }
        out.add(new Event(Event.Kind.NEW_MATCH, null, -1, 0, midMatch, null, 0, 0, nowMs));
    }

    /** 8x10 grey thumbnail of the card art above the badge, normalised. */
    private float[] signature(int[] argb, int w, int h, Row row, int i) {
        int x0 = row.lx + slotX(i) + 3, y0 = row.ly + row.geo.badgeY - 30;
        if (x0 < 0 || y0 < 0 || x0 + 24 > w || y0 + 24 > h) return null;
        float[] v = new float[8 * 8];
        for (int y = 0; y < 24; y++)
            for (int x = 0; x < 24; x++) {
                int c = argb[(y0 + y) * w + x0 + x];
                v[(y / 3) * 8 + x / 3] += 0.299f * ((c >> 16) & 255) + 0.587f * ((c >> 8) & 255) + 0.114f * (c & 255);
            }
        return normalise(v);
    }

    private static float dot(float[] a, float[] b) {
        float s = 0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    // ---- badge + digit ---------------------------------------------------------------------

    private static final float[] DISK = new float[13 * 13];
    static {
        float m = 0;
        for (int y = 0; y < 13; y++) for (int x = 0; x < 13; x++) {
            float v = Math.hypot(y - 6, x - 6) <= 5 ? 1 : 0;
            DISK[y * 13 + x] = v; m += v;
        }
        m /= DISK.length;
        for (int i = 0; i < DISK.length; i++) DISK[i] -= m;
    }

    private static boolean purple(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r > 100 && b > 100 && g < 130 && r + b > 2.3f * g;
    }

    /** Centre of the cost badge on a slot's card, or null if there's no card there. */
    int[] findBadge(int[] argb, int w, int h, Row row, int i) {
        // The badge sits at a fixed spot on the card; search only a few pixels around it so
        // purple card art (Bowler, Electro Spirit...) can't be mistaken for it.
        final int R = 3;
        int ex = row.lx + slotX(i) + 15, ey = row.ly + row.geo.badgeY;
        int xa = ex - 6 - R, ya = ey - 6 - R;
        int ww = 13 + 2 * R, hh = 13 + 2 * R;
        if (xa < 0 || ya < 0 || xa + ww > w || ya + hh > h) return null;
        float[] P = new float[ww * hh];
        int cnt = 0;
        for (int y = 0; y < hh; y++)
            for (int x = 0; x < ww; x++)
                if (purple(argb[(ya + y) * w + xa + x])) { P[y * ww + x] = 1; cnt++; }
        if (cnt < 25) return null;
        float best = -1e9f;
        int bx = 0, by = 0;
        for (int y = 0; y + 13 <= hh; y++)
            for (int x = 0; x + 13 <= ww; x++) {
                float s = 0;
                for (int j = 0; j < 13; j++)
                    for (int k = 0; k < 13; k++) s += P[(y + j) * ww + x + k] * DISK[j * 13 + k];
                if (s > best) { best = s; bx = x; by = y; }
            }
        int cx = xa + bx + 6, cy = ya + by + 6;
        if (cx - 6 < 0 || cy - 6 < 0 || cx + 7 > w || cy + 7 > h) return null;
        int ring = 0, ringN = 0;
        for (int y = -6; y <= 6; y++)
            for (int x = -6; x <= 6; x++) {
                double r = Math.hypot(y, x);
                if (r > 3 && r <= 5) {
                    ringN++;
                    if (purple(argb[(cy + y) * w + cx + x])) ring++;
                }
            }
        return ring >= 0.55f * ringN ? new int[]{cx, cy} : null;
    }

    /** Reads the digit on a badge centred at (cx, cy): nearest examples vote. */
    int readDigit(int[] argb, int w, int h, int cx, int cy, float[] simOut) {
        float[] wmap = new float[13 * 13];
        for (int y = 0; y < 13; y++)
            for (int x = 0; x < 13; x++) {
                if (Math.hypot(y - 6, x - 6) > 4.2) continue;
                int c = argb[(cy - 6 + y) * w + cx - 6 + x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                int mn = Math.min(r, Math.min(g, b)), mx = Math.max(r, Math.max(g, b));
                wmap[y * 13 + x] = mn - 0.5f * (mx - mn);
            }
        float[][] shifts = new float[9][];
        int s = 0;
        for (int dy = -1; dy <= 1; dy++)
            for (int dx = -1; dx <= 1; dx++) {
                float[] v = new float[81];
                for (int y = 0; y < 9; y++)
                    for (int x = 0; x < 9; x++) v[y * 9 + x] = wmap[(2 + dy + y) * 13 + 2 + dx + x];
                shifts[s++] = normalise(v);
            }
        // best shift per example, then top-7 vote
        final int K = 7;
        float[] topSim = new float[K];
        int[] topLab = new int[K];
        java.util.Arrays.fill(topSim, -2);
        for (int e = 0; e < digitEx.length; e++) {
            float best = -2;
            for (float[] q : shifts) {
                float dot = 0;
                float[] ex = digitEx[e];
                for (int k = 0; k < 81; k++) dot += q[k] * ex[k];
                if (dot > best) best = dot;
            }
            if (best > topSim[K - 1]) {
                int p = K - 1;
                while (p > 0 && topSim[p - 1] < best) { topSim[p] = topSim[p - 1]; topLab[p] = topLab[p - 1]; p--; }
                topSim[p] = best;
                topLab[p] = digitLab[e];
            }
        }
        int[] votes = new int[10];
        for (int k = 0; k < K; k++) if (topSim[k] > -2) votes[topLab[k]]++;
        int bestD = 0;
        for (int d = 1; d < 10; d++) if (votes[d] > votes[bestD]) bestD = d;
        simOut[0] = topSim[0];
        return bestD;
    }

    // ---- helpers -------------------------------------------------------------------------------

    private static float meanAbsDiff(float[] a, float[] b, int w, int h, int x0, int y0, int rw, int rh) {
        int xa = Math.max(0, x0), ya = Math.max(0, y0);
        int xb = Math.min(w, x0 + rw), yb = Math.min(h, y0 + rh);
        if (xb <= xa || yb <= ya) return 0;
        float s = 0;
        for (int y = ya; y < yb; y++) {
            int o = y * w;
            for (int x = xa; x < xb; x++) s += Math.abs(a[o + x] - b[o + x]);
        }
        return s / ((xb - xa) * (yb - ya));
    }

    private static float[] normalise(float[] v) {
        float m = 0;
        for (float x : v) m += x;
        m /= v.length;
        float ss = 0;
        float[] o = new float[v.length];
        for (int i = 0; i < v.length; i++) { o[i] = v[i] - m; ss += o[i] * o[i]; }
        float n = (float) Math.sqrt(ss) + 1e-6f;
        for (int i = 0; i < o.length; i++) o[i] /= n;
        return o;
    }
}
