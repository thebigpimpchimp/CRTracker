package com.crtracker.engine;

import static org.junit.Assert.*;

import java.util.Arrays;
import org.junit.Test;

public class EngineTest {

    private static final double EPS = 1e-6;

    @Test
    public void handUnknownUntilCardsCycleBack() {
        PlayerTracker p = new PlayerTracker("t");
        String[] plays = {"hog_rider", "the_log", "musketeer", "ice_spirit"};
        for (String c : plays) p.play(c, 0, 0);
        // All 4 played cards are in the queue; hand is still 4 unknowns.
        assertEquals(Arrays.asList(null, null, null, null), p.hand());
        assertEquals("hog_rider", p.next());

        p.play("cannon", 0, 0);
        // hog_rider came back into hand
        assertEquals(Arrays.asList("hog_rider", null, null, null), p.hand());
        assertEquals("the_log", p.next());
        assertEquals(Arrays.asList("the_log", "musketeer", "ice_spirit", "cannon"), p.queue());
    }

    @Test
    public void fullCycleKnowsWholeHand() {
        PlayerTracker p = new PlayerTracker("t");
        String[] deck = {"a", "b", "c", "d", "e", "f", "g", "h"};
        // Fake ids are fine for the tracker; it doesn't look costs up.
        for (String c : deck) p.play(c, 0, 0);
        assertEquals(Arrays.asList("a", "b", "c", "d"), p.hand());
        assertEquals(Arrays.asList("e", "f", "g", "h"), p.queue());
        p.play("b", 0, 0);
        assertFalse(p.hand().contains("b"));
        assertTrue(p.hand().contains("e"));
        assertEquals("f", p.next());
    }

    @Test
    public void undoRefundsAndUnreveals() {
        PlayerTracker p = new PlayerTracker("t");
        p.play("x", 3, 0);
        assertEquals(2.0, p.getElixir(), EPS);
        assertTrue(p.undo());
        assertEquals(5.0, p.getElixir(), EPS);
        assertTrue(p.revealed().isEmpty());
    }

    @Test
    public void elixirRegenAndPhases() {
        Match m = new Match();
        m.start();
        m.tick(2.8);
        assertEquals(6.0, m.blue.getElixir(), EPS);
        m.tick(20);           // capped at 10, rest leaks
        assertEquals(10.0, m.blue.getElixir(), EPS);
        assertTrue(m.blue.getLeaked() > 0);

        Match d = new Match();
        d.start();
        d.tick(Match.DOUBLE_AT);
        d.blue.adjustElixir(-10);
        d.tick(1.4);          // double elixir: 1 per 1.4s
        assertEquals(1.0, d.blue.getElixir(), EPS);
        assertEquals(2, d.multiplier());
    }

    @Test
    public void tickAcrossBoundarySplitsRate() {
        Match m = new Match();
        m.start();
        m.tick(Match.DOUBLE_AT - 1.4);
        m.blue.adjustElixir(-10);
        m.tick(1.4 + 1.4);   // 1.4s at 1x (0.5) + 1.4s at 2x (1.0)
        assertEquals(1.5, m.blue.getElixir(), EPS);
    }

    @Test
    public void mirrorCostsLastPlusOne() {
        Match m = new Match();
        m.play(Match.Side.RED, "hog_rider");     // 4
        assertEquals(5.0, m.costOf(Match.Side.RED, CardDb.MIRROR), EPS);
        m.play(Match.Side.RED, CardDb.MIRROR);
        assertEquals(0.0, m.red.getElixir(), EPS);  // 5 - 4 - 5 clamps at 0
    }

    @Test
    public void autoPlayIgnoresRepeatSighting() {
        Match m = new Match();
        m.start();
        assertTrue(m.autoPlay(Match.Side.BLUE, "zap"));
        m.tick(0.5);
        assertFalse(m.autoPlay(Match.Side.BLUE, "zap"));
        assertEquals(1, m.blue.history().size());
        // other player can play the same card
        assertTrue(m.autoPlay(Match.Side.RED, "zap"));
    }

    @Test
    public void undoAcrossPlayers() {
        Match m = new Match();
        m.play(Match.Side.BLUE, "knight");
        m.play(Match.Side.RED, "arrows");
        m.undo();
        assertTrue(m.red.history().isEmpty());
        assertEquals(1, m.blue.history().size());
    }

    @Test
    public void fileNamesMapToIds() {
        assertEquals("hog_rider", CardDb.idFromFileName("Hog Rider.png"));
        assertEquals("mini_pekka", CardDb.idFromFileName("mini_pekka_2.png"));
        assertEquals("x_bow", CardDb.idFromFileName("X-Bow.png"));
        assertNull(CardDb.idFromFileName("not_a_card.png"));
    }
}
