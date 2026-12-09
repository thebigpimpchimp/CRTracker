package com.crtracker.engine;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.List;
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

    @Test
    public void abilitiesCostElixirButDontCycle() {
        Match m = new Match();
        for (String c : new String[]{"archer_queen", "hog_rider", "the_log", "ice_spirit"}) {
            m.play(Match.Side.BLUE, c);
        }
        m.blue.adjustElixir(10);
        m.play(Match.Side.BLUE, "ability_archer_queen");
        assertEquals(9.0, m.blue.getElixir(), EPS);
        assertEquals("archer_queen", m.blue.next());             // cycle unchanged
        assertEquals(4, m.blue.queue().size());
        assertFalse(m.blue.revealed().contains("ability_archer_queen"));
        assertTrue(m.blue.abilitiesUsed().contains("ability_archer_queen"));
        assertEquals("ability_archer_queen", CardDb.abilityOf("archer_queen"));
        // Mirror copies the last real card, not the ability
        assertEquals(2.0, m.costOf(Match.Side.BLUE, CardDb.MIRROR), EPS);   // ice spirit 1 + 1
        m.undo();
        assertEquals(10.0, m.blue.getElixir(), EPS);
        assertTrue(m.blue.abilitiesUsed().isEmpty());
    }

    @Test
    public void autoAbilityDebounced() {
        Match m = new Match();
        m.start();
        assertTrue(m.autoPlay(Match.Side.RED, "ability_monk"));
        m.tick(1.0);
        assertFalse(m.autoPlay(Match.Side.RED, "ability_monk"));
        m.tick(3.0);
        assertTrue(m.autoPlay(Match.Side.RED, "ability_monk"));
    }

    @Test
    public void eventsStartSyncAndEnd() {
        Match m = new Match();
        m.play(Match.Side.BLUE, "knight");                       // leftover from an old match
        m.tick(50);
        assertTrue(m.handleEvent(CardDb.EVENT_MATCH_START));     // new match: resets
        assertTrue(m.isRunning());
        assertTrue(m.blue.history().isEmpty());
        assertFalse(m.handleEvent(CardDb.EVENT_MATCH_START));    // seen again: ignored

        m.tick(117);                                             // clock 3s behind the game
        assertTrue(m.handleEvent(CardDb.EVENT_DOUBLE));
        assertEquals(Match.DOUBLE_AT, m.getElapsed(), EPS);
        assertEquals(2, m.multiplier());

        assertTrue(m.handleEvent(CardDb.EVENT_MATCH_END));
        assertFalse(m.isRunning());
        assertTrue(m.isFinished());
        // next detected card means a new match
        assertTrue(m.autoPlay(Match.Side.RED, "zap"));
        assertTrue(m.isRunning());
        assertFalse(m.isFinished());
        assertEquals(1, m.red.history().size());
        assertEquals(3.0, m.red.getElixir(), EPS);
    }

    @Test
    public void farOffSyncIgnored() {
        Match m = new Match();
        m.start();
        m.tick(10);
        assertFalse(m.handleEvent(CardDb.EVENT_TRIPLE));         // can't be triple at 0:10
        assertEquals(10, m.getElapsed(), EPS);
    }

    @Test
    public void costOverrides() {
        try {
            List<String> bad = CardDb.applyOverrides("hog_rider=5\nability_hero_valkyrie = 2, nonsense, zap=x");
            assertEquals(5, CardDb.get("hog_rider").cost);
            assertTrue(CardDb.isAbility("ability_hero_valkyrie"));
            assertEquals(2, CardDb.get("ability_hero_valkyrie").cost);
            assertEquals(2, bad.size());
            CardDb.applyOverrides("");
            assertEquals(4, CardDb.get("hog_rider").cost);
        } finally {
            CardDb.applyOverrides("");
        }
    }

    @Test
    public void templateFileNames() {
        assertEquals("hog_rider", CardDb.idFromFileName("hog_rider__cw270_51234.png"));
        assertEquals(270, CardDb.captureWidthFromFileName("hog_rider__cw270_51234.png"));
        assertEquals(0, CardDb.captureWidthFromFileName("Hog Rider.png"));
        assertEquals(CardDb.EVENT_MATCH_START, CardDb.idFromFileName("event_match_start__cw270_1.png"));
        assertEquals("ability_monk", CardDb.idFromFileName("ability_monk_2.png"));
    }

    @Test
    public void spectatorCardsChargeWhenCostArrives() {
        try {
            Match m = new Match();
            m.start();
            CardDb.dynamic("r0", "R1", 0);                  // cost not read yet
            m.play(Match.Side.RED, "r0");
            assertEquals(5.0, m.red.getElixir(), EPS);
            CardDb.dynamic("r0", "R1", 4);
            m.resolveCost(Match.Side.RED, "r0", 4);
            assertEquals(1.0, m.red.getElixir(), EPS);
            m.resolveCost(Match.Side.RED, "r0", 4);         // only charged once
            assertEquals(1.0, m.red.getElixir(), EPS);
            m.red.adjustElixir(10);
            m.play(Match.Side.RED, "r0");                   // later plays use the known cost
            assertEquals(6.0, m.red.getElixir(), EPS);
            assertFalse(CardDb.all().contains(CardDb.get("r0")));   // not in the picker
            CardDb.clearDynamic();
            assertNull(CardDb.get("r0"));
        } finally {
            CardDb.clearDynamic();
        }
    }
}
