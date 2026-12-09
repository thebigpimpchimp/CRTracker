package com.crtracker.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * Tracks one player's card cycle and elixir.
 *
 * Clash Royale cycle: 8-card deck, 4 in hand, 4 waiting in a queue. A played card goes to the
 * back of the queue and the front of the queue comes into hand. So, at any moment:
 *   - the queue is exactly the last 4 cards played (oldest first),
 *   - the next card to come into hand is the 4th-most-recent play,
 *   - the hand is every known deck card that is NOT among the last 4 plays.
 * Before 4 plays the queue still holds unknown starting cards, shown as "?".
 */
public class PlayerTracker {

    public static final double START_ELIXIR = 5.0;
    public static final double MAX_ELIXIR = 10.0;

    public final String label;

    /** Distinct cards seen from this player, in order of first appearance (max 8). */
    private final List<String> revealed = new ArrayList<>();
    /** Every play, in order (card ids, Mirror logged as "mirror"). */
    private final List<String> history = new ArrayList<>();
    /** Elixir cost actually charged for each play (parallel to history), for undo. */
    private final List<Double> charged = new ArrayList<>();
    /** Match time (seconds) of each play, parallel to history. */
    private final List<Double> times = new ArrayList<>();

    private double elixir = START_ELIXIR;
    private double leaked = 0;

    public PlayerTracker(String label) {
        this.label = label;
    }

    public void reset() {
        revealed.clear();
        history.clear();
        charged.clear();
        times.clear();
        elixir = START_ELIXIR;
        leaked = 0;
    }

    // ---- elixir -------------------------------------------------------------------------

    public void addElixir(double amount) {
        elixir += amount;
        if (elixir > MAX_ELIXIR) {
            leaked += elixir - MAX_ELIXIR;
            elixir = MAX_ELIXIR;
        }
        if (elixir < 0) elixir = 0;
    }

    /** Manual correction (e.g. champion ability, Elixir Collector, or a drifted estimate). */
    public void adjustElixir(double delta) {
        elixir = Math.max(0, Math.min(MAX_ELIXIR, elixir + delta));
    }

    public double getElixir() { return elixir; }
    public double getLeaked() { return leaked; }

    // ---- plays --------------------------------------------------------------------------

    /**
     * Records a play. Returns false if it looks like a duplicate (the card is still in this
     * player's queue, so it can't have been played again) — callers may still force it.
     */
    public boolean isPlausible(String cardId) {
        // The same card can't be played again until 4 other plays have pushed it back to hand.
        return !queue().contains(cardId);
    }

    public void play(String cardId, double cost, double matchTime) {
        history.add(cardId);
        charged.add(cost);
        times.add(matchTime);
        if (!revealed.contains(cardId)) revealed.add(cardId);
        // Spend elixir. If we go below 0 our estimate was low; clamp, which self-corrects.
        elixir -= cost;
        if (elixir < 0) elixir = 0;
    }

    /** Removes the last play and refunds its cost. Returns false if nothing to undo. */
    public boolean undo() {
        if (history.isEmpty()) return false;
        int i = history.size() - 1;
        String id = history.remove(i);
        double cost = charged.remove(i);
        times.remove(i);
        adjustElixir(cost);
        if (!history.contains(id)) revealed.remove(id);
        return true;
    }

    /** Time of this player's most recent play of the card, or -1. */
    public double lastPlayTime(String cardId) {
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i).equals(cardId)) return times.get(i);
        }
        return -1;
    }

    // ---- cycle views --------------------------------------------------------------------

    /** Known cards in the queue, oldest first (the last up-to-4 plays). */
    public List<String> queue() {
        int from = Math.max(0, history.size() - 4);
        return new ArrayList<>(history.subList(from, history.size()));
    }

    /**
     * The 4 hand slots. Known cards first, then null for each unknown slot.
     * Order of known cards: the one that has been in hand longest comes first.
     */
    public List<String> hand() {
        List<String> q = queue();
        List<String> known = new ArrayList<>();
        // Walk history backwards past the queue: the most recently returned card is the
        // one played longest ago among those back in hand, so reverse at the end.
        for (int i = history.size() - 5; i >= 0 && known.size() < 4; i--) {
            String id = history.get(i);
            if (!q.contains(id) && !known.contains(id)) known.add(id);
        }
        // Revealed cards never seen in history before the queue can't exist (every revealed
        // card was played), so "known" is complete.
        java.util.Collections.reverse(known);
        List<String> hand = new ArrayList<>(known);
        while (hand.size() < 4) hand.add(null);
        return hand;
    }

    /** Card that comes into hand after this player's next play, or null if unknown. */
    public String next() {
        return history.size() >= 4 ? history.get(history.size() - 4) : null;
    }

    public List<String> revealed() { return new ArrayList<>(revealed); }
    public List<String> history() { return new ArrayList<>(history); }

    public String lastPlayed() {
        return history.isEmpty() ? null : history.get(history.size() - 1);
    }

    /** Cost of the most recent non-Mirror play (what Mirror would copy), or -1. */
    public double lastMirrorableCost() {
        for (int i = history.size() - 1; i >= 0; i--) {
            if (!history.get(i).equals(CardDb.MIRROR)) return charged.get(i);
        }
        return -1;
    }
}
