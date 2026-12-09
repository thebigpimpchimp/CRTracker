package com.crtracker.detect;

import static org.junit.Assert.*;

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
}
