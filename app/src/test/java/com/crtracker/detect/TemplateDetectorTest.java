package com.crtracker.detect;

import static org.junit.Assert.*;

import com.crtracker.engine.CardDb;
import com.crtracker.engine.Match;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.Test;

/** Synthetic test: paste a random "icon" with a coloured border into a noisy frame. */
public class TemplateDetectorTest {

    private static int[] randomIcon(Random r, int w, int h) {
        int[] p = new int[w * h];
        for (int i = 0; i < p.length; i++) {
            int v = r.nextInt(256);
            p[i] = 0xFF000000 | (v << 16) | (r.nextInt(256) << 8) | r.nextInt(256);
        }
        return p;
    }

    private static int[] background(int w, int h) {
        int[] f = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int v = 60 + ((x * 7 + y * 3) % 40);
                f[y * w + x] = 0xFF000000 | (v << 16) | ((v + 30) << 8) | v; // greenish arena
            }
        return f;
    }

    private static void paste(int[] f, int fw, int[] icon, int iw, int ih, int x0, int y0, int border) {
        for (int y = -3; y < ih + 3; y++)
            for (int x = -3; x < iw + 3; x++) {
                int i = (y0 + y) * fw + (x0 + x);
                boolean in = x >= 0 && y >= 0 && x < iw && y < ih;
                f[i] = in ? icon[y * iw + x] : border;
            }
    }

    @Test
    public void findsPastedIconAndOwner() {
        Random r = new Random(1);
        int W = 180, H = 320;
        int[] hog = randomIcon(r, 20, 24), zap = randomIcon(r, 20, 24);
        TemplateDetector d = new TemplateDetector();
        d.setTemplates(Arrays.asList(
                new TemplateDetector.Template("hog_rider", hog, 20, 24),
                new TemplateDetector.Template("zap", zap, 20, 24)));

        int[] f0 = background(W, H);
        assertTrue(d.process(f0, W, H, 0).isEmpty());          // first frame primes

        int[] f1 = background(W, H);
        paste(f1, W, hog, 20, 24, 61, 50, 0xFFD02020);        // red border, top half
        List<TemplateDetector.Detection> hits = d.process(f1, W, H, 200);
        assertEquals(hits.toString(), 1, hits.size());
        assertEquals("hog_rider", hits.get(0).cardId);
        assertEquals(Match.Side.RED, hits.get(0).side);

        // Same icon still on screen next frame: debounced
        assertTrue(d.process(f1, W, H, 400).isEmpty());

        int[] f2 = f1.clone();
        paste(f2, W, zap, 20, 24, 100, 200, 0xFF2040E0);      // blue border
        hits = d.process(f2, W, H, 600);
        assertEquals(hits.toString(), 1, hits.size());
        assertEquals("zap", hits.get(0).cardId);
        assertEquals(Match.Side.BLUE, hits.get(0).side);
    }

    @Test
    public void staticScreenGivesNothing() {
        Random r = new Random(2);
        int W = 180, H = 320;
        int[] hog = randomIcon(r, 20, 24);
        TemplateDetector d = new TemplateDetector();
        d.setTemplates(Arrays.asList(new TemplateDetector.Template("hog_rider", hog, 20, 24)));
        int[] f = background(W, H);
        paste(f, W, hog, 20, 24, 60, 50, 0xFFD02020);
        d.process(f, W, H, 0);
        // Icon was there from the start and never changed -> not a new deploy
        assertTrue(d.process(f, W, H, 2000).isEmpty());
    }

    /** Smooth banner-like pattern (like text/graphics, not noise). */
    private static int[] smoothIcon(int w, int h, int seed) {
        int[] p = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int v = (int) (128 + 90 * Math.sin(x * 0.35 + seed) * Math.cos(y * 0.5 + seed * 0.7));
                p[y * w + x] = 0xFF000000 | (v << 16) | (v << 8) | Math.min(255, v + 40);
            }
        return p;
    }

    private static void pastePlain(int[] f, int fw, int[] icon, int iw, int ih, int x0, int y0) {
        for (int y = 0; y < ih; y++)
            System.arraycopy(icon, y * iw, f, (y0 + y) * fw + x0, iw);
    }

    @Test
    public void staticEventFoundWithoutMotionAndDebounced() {
        int W = 180, H = 320;
        int[] clock = smoothIcon(40, 14, 3);
        TemplateDetector d = new TemplateDetector();
        d.setTemplates(Arrays.asList(new TemplateDetector.Template(CardDb.EVENT_MATCH_START, clock, 40, 14)));
        int[] f = background(W, H);
        pastePlain(f, W, clock, 40, 14, 131, 9);           // odd position, top corner
        assertTrue(d.process(f, W, H, 0).isEmpty());        // first frame primes
        List<TemplateDetector.Detection> hits = d.process(f, W, H, 1100);  // nothing moved
        assertEquals(hits.toString(), 1, hits.size());
        assertTrue(hits.get(0).isEvent());
        assertEquals(CardDb.EVENT_MATCH_START, hits.get(0).cardId);
        assertEquals(131, hits.get(0).x);
        assertEquals(9, hits.get(0).y);
        assertTrue(d.process(f, W, H, 2200).isEmpty());     // debounced
        assertEquals(1, d.process(f, W, H, 20000).size());  // seen again much later
    }

    @Test
    public void eventAbsentGivesNothing() {
        int W = 180, H = 320;
        TemplateDetector d = new TemplateDetector();
        d.setTemplates(Arrays.asList(
                new TemplateDetector.Template(CardDb.EVENT_DOUBLE, smoothIcon(40, 14, 3), 40, 14)));
        int[] f = background(W, H);
        int[] other = new int[40 * 14];                    // a different banner: diagonal stripes
        for (int i = 0; i < other.length; i++) {
            int x = i % 40, y = i / 40;
            int v = ((x + 2 * y) / 5) % 2 == 0 ? 220 : 40;
            other[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        pastePlain(f, W, other, 40, 14, 60, 100);
        d.process(f, W, H, 0);
        assertTrue(d.process(f, W, H, 1100).isEmpty());
    }

    @Test
    public void abilityIconDetectedLikeACard() {
        Random r = new Random(5);
        int W = 180, H = 320;
        int[] cloak = randomIcon(r, 18, 18);
        TemplateDetector d = new TemplateDetector();
        d.setTemplates(Arrays.asList(new TemplateDetector.Template("ability_archer_queen", cloak, 18, 18)));
        d.process(background(W, H), W, H, 0);
        int[] f = background(W, H);
        paste(f, W, cloak, 18, 18, 90, 210, 0xFF2040E0);
        List<TemplateDetector.Detection> hits = d.process(f, W, H, 150);
        assertEquals(hits.toString(), 1, hits.size());
        assertEquals("ability_archer_queen", hits.get(0).cardId);
        assertEquals(Match.Side.BLUE, hits.get(0).side);
    }
}
