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
 *
 * Champion/Hero abilities cost elixir but are not cards, so they never enter the cycle.
 */
public class PlayerTracker {

    public static final double START_ELIXIR = 5.0;
    public static final double MAX_ELIXIR = 10.0;

    public final String label;

    /** Distinct cards seen from this player, in order of first appearance (max 8). */
    private final List<String> revealed = new ArrayList<>();
    /** Abilities this player has used, in order of first use. */
    private final List<String> abilitiesUsed = new ArrayList<>();
    /** Every play including abilities, in order. */
    private final List<String> history = new ArrayList<>();
    /** Elixir charged for each play (parallel to history), for undo. */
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
        abilitiesUsed.clear();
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

    /** Manual correction (e.g. Elixir Collector, or a drifted estimate). */
    public void adjustElixir(double delta) {
        elixir = Math.max(0, Math.min(MAX_ELIXIR, elixir + delta));
    }

    public double getElixir() { return elixir; }
    public double getLeaked() { return leaked; }

    // ---- plays --------------------------------------------------------------------------

    /**
     * False if the card can't really have been played now: it's still in this player's queue,
     * so it needs 4 other plays before it's back in hand. Abilities are always plausible.
     */
    public boolean isPlausible(String cardId) {
        return CardDb.isAbility(cardId) || !queue().contains(cardId);
    }

    public void play(String cardId, double cost, double matchTime) {
        history.add(cardId);
        charged.add(cost);
        times.add(matchTime);
        if (CardDb.isAbility(cardId)) {
            if (!abilitiesUsed.contains(cardId)) abilitiesUsed.add(cardId);
        } else if (!revealed.contains(cardId)) {
            revealed.add(cardId);
        }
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
        if (!history.contains(id)) {
            revealed.remove(id);
            abilitiesUsed.remove(id);
        }
        return true;
    }

    /**
     * The card's cost became known after it was played (spectator badge read a moment later):
     * charge it now for any of its plays that were recorded at 0. Returns elixir charged.
     */
    public double chargeLateCost(String cardId, double cost) {
        double total = 0;
        for (int i = 0; i < history.size(); i++) {
            if (history.get(i).equals(cardId) && charged.get(i) == 0 && cost > 0) {
                charged.set(i, cost);
                total += cost;
            }
        }
        elixir = Math.max(0, elixir - total);
        return total;
    }

    /** Time of this player's most recent play of the card/ability, or -1. */
    public double lastPlayTime(String cardId) {
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i).equals(cardId)) return times.get(i);
        }
        return -1;
    }

    // ---- cycle views (cards only) -------------------------------------------------------

    private List<String> cycle() {
        List<String> c = new ArrayList<>();
        for (String id : history) if (!CardDb.isAbility(id)) c.add(id);
        return c;
    }

    /** Known cards in the queue, oldest first (the last up-to-4 card plays). */
    public List<String> queue() {
        List<String> c = cycle();
        return new ArrayList<>(c.subList(Math.max(0, c.size() - 4), c.size()));
    }

    /**
     * The 4 hand slots: known cards first (the one back in hand longest first), then null
     * for each unknown slot.
     */
    public List<String> hand() {
        List<String> c = cycle();
        List<String> q = queue();
        List<String> known = new ArrayList<>();
        for (int i = c.size() - 5; i >= 0 && known.size() < 4; i--) {
            String id = c.get(i);
            if (!q.contains(id) && !known.contains(id)) known.add(id);
        }
        java.util.Collections.reverse(known);
        List<String> hand = new ArrayList<>(known);
        while (hand.size() < 4) hand.add(null);
        return hand;
    }

    /** Card that comes into hand after this player's next card, or null if unknown. */
    public String next() {
        List<String> c = cycle();
        return c.size() >= 4 ? c.get(c.size() - 4) : null;
    }

    public List<String> revealed() { return new ArrayList<>(revealed); }
    public List<String> abilitiesUsed() { return new ArrayList<>(abilitiesUsed); }
    public List<String> history() { return new ArrayList<>(history); }

    /** Cost of the most recent real card play other than Mirror (what Mirror copies), or -1. */
    public double lastMirrorableCost() {
        for (int i = history.size() - 1; i >= 0; i--) {
            String id = history.get(i);
            if (!id.equals(CardDb.MIRROR) && !CardDb.isAbility(id)) return charged.get(i);
        }
        return -1;
    }
}
