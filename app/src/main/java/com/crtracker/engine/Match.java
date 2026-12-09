package com.crtracker.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * The match: a clock, two players, elixir regeneration and an undo log.
 * Not thread-safe: call it from one thread (the overlay's main thread).
 */
public class Match {

    public enum Side { BLUE, RED }

    public interface Listener { void onMatchChanged(); }

    // ---- timing rules (edit here if Supercell changes them) ------------------------------
    /** Seconds per elixir at 1x. */
    public static double BASE_SECONDS_PER_ELIXIR = 2.8;
    /** Elapsed seconds when double elixir starts (last minute of regulation). */
    public static double DOUBLE_AT = 120;
    /** Regulation length in seconds. */
    public static double REGULATION = 180;
    /** Elapsed seconds when triple elixir starts (inside overtime). */
    public static double TRIPLE_AT = 240;
    /** Total match length including overtime. */
    public static double MATCH_END = 300;

    public final PlayerTracker blue = new PlayerTracker("Blue");
    public final PlayerTracker red = new PlayerTracker("Red");

    private double elapsed = 0;
    private boolean running = false;
    /** True once a match has finished (end screen seen, or the clock ran out). */
    private boolean finished = false;
    /** 0 = automatic from clock, otherwise forced 1/2/3. */
    private int forcedMultiplier = 0;

    private final List<Side> undoLog = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();

    private static Match instance;

    public static synchronized Match get() {
        if (instance == null) instance = new Match();
        return instance;
    }

    public void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    private void changed() {
        for (Listener l : new ArrayList<>(listeners)) l.onMatchChanged();
    }

    public PlayerTracker player(Side side) { return side == Side.BLUE ? blue : red; }

    // ---- clock --------------------------------------------------------------------------

    public void start() { running = true; changed(); }
    public void pause() { running = false; changed(); }
    public boolean isRunning() { return running; }

    public void reset() {
        blue.reset();
        red.reset();
        elapsed = 0;
        running = false;
        finished = false;
        forcedMultiplier = 0;
        undoLog.clear();
        changed();
    }

    public boolean isFinished() { return finished; }

    /** Nudge the clock if it drifted from the in-game timer. */
    public void shiftClock(double seconds) {
        elapsed = Math.max(0, elapsed + seconds);
        changed();
    }

    public double getElapsed() { return elapsed; }

    public int autoMultiplier() {
        if (elapsed >= TRIPLE_AT) return 3;
        if (elapsed >= DOUBLE_AT) return 2;
        return 1;
    }

    public int multiplier() { return forcedMultiplier != 0 ? forcedMultiplier : autoMultiplier(); }
    public int getForcedMultiplier() { return forcedMultiplier; }

    /** Cycles auto -> 1x -> 2x -> 3x -> auto. */
    public void cycleMultiplier() {
        forcedMultiplier = (forcedMultiplier + 1) % 4;
        changed();
    }

    public boolean inOvertime() { return elapsed >= REGULATION; }

    /** Clock text as the game shows it: time remaining in regulation, then in overtime. */
    public String clockText() {
        double remaining = elapsed < REGULATION ? REGULATION - elapsed : MATCH_END - elapsed;
        int s = (int) Math.max(0, Math.ceil(remaining));
        return (inOvertime() ? "OT " : "") + (s / 60) + ":" + String.format("%02d", s % 60);
    }

    /** Advance time; call often (e.g. every 100 ms). */
    public void tick(double dtSeconds) {
        if (!running || dtSeconds <= 0) return;
        // Split the step at phase boundaries so the rate changes at the right moment.
        while (dtSeconds > 1e-9) {
            double nextBoundary = elapsed < DOUBLE_AT ? DOUBLE_AT
                    : elapsed < TRIPLE_AT ? TRIPLE_AT : Double.MAX_VALUE;
            double step = Math.min(dtSeconds, nextBoundary - elapsed);
            double gain = step * multiplier() / BASE_SECONDS_PER_ELIXIR;
            blue.addElixir(gain);
            red.addElixir(gain);
            elapsed += step;
            dtSeconds -= step;
        }
        if (elapsed >= MATCH_END) {
            running = false;
            finished = true;
        }
        changed();
    }

    // ---- plays --------------------------------------------------------------------------

    /** Cost to charge for a card, resolving Mirror (= last card + 1). */
    public double costOf(Side side, String cardId) {
        if (CardDb.MIRROR.equals(cardId)) {
            double last = player(side).lastMirrorableCost();
            return last < 0 ? 0 : last + 1;
        }
        CardDb.Card c = CardDb.get(cardId);
        return c == null ? 0 : c.cost;
    }

    /** Manual play from the overlay: always recorded. Starts the clock if it wasn't running. */
    public void play(Side side, String cardId) {
        if (!running && elapsed == 0) running = true;
        if (finished) {   // first play after a finished match = new match
            reset();
            running = true;
        }
        player(side).play(cardId, costOf(side, cardId), elapsed);
        undoLog.add(side);
        changed();
    }

    /**
     * Play reported by screen reading. Ignored when it's almost certainly a repeat sighting of
     * the same deploy (card still in that player's queue, or the same ability, seen within the
     * last few seconds). If the previous match is over, a play means a new match has begun,
     * so the tracker resets and starts. Returns true if recorded.
     */
    public boolean autoPlay(Side side, String cardId) {
        if (finished) {
            reset();
            start();
        }
        PlayerTracker p = player(side);
        double last = p.lastPlayTime(cardId);
        if (CardDb.isAbility(cardId)) {
            if (last >= 0 && elapsed - last < 2.5) return false;
        } else if (!p.isPlausible(cardId)) {
            if (last >= 0 && elapsed - last < 6) return false;
        }
        play(side, cardId);
        return true;
    }

    /**
     * A match event recognised on screen. Start resets and starts the tracker; the elixir
     * phase events snap the clock to the moment they really happen, which corrects drift.
     * Returns true if it changed anything.
     */
    public boolean handleEvent(String event) {
        switch (event) {
            case CardDb.EVENT_MATCH_START:
                // Already tracking a match that just started: nothing to do.
                if (running && !finished && elapsed < 10) return false;
                reset();
                start();
                return true;
            case CardDb.EVENT_DOUBLE:
                return syncTo(DOUBLE_AT);
            case CardDb.EVENT_OVERTIME:
                return syncTo(REGULATION);
            case CardDb.EVENT_TRIPLE:
                return syncTo(TRIPLE_AT);
            case CardDb.EVENT_MATCH_END:
                if (finished) return false;
                running = false;
                finished = true;
                changed();
                return true;
        }
        return false;
    }

    /** Snap the clock to a known moment if we're tracking and roughly there already. */
    private boolean syncTo(double moment) {
        if (finished || Math.abs(elapsed - moment) > 45) return false;
        elapsed = moment;
        forcedMultiplier = 0;
        if (!running) running = true;
        changed();
        return true;
    }

    /** A spectator card's cost was read after it was already played: charge it now. */
    public void resolveCost(Side side, String cardId, int cost) {
        if (cost <= 0) return;
        if (player(side).chargeLateCost(cardId, cost) > 0) changed();
    }

    /** Ask listeners to redraw (e.g. a card picture arrived). */
    public void notifyChanged() { changed(); }

    /** New match seen on screen (spectator rows). */
    public void newMatchFromScreen() {
        reset();
        start();
    }

    public void adjustElixir(Side side, double delta) {
        player(side).adjustElixir(delta);
        changed();
    }

    public boolean undo() {
        if (undoLog.isEmpty()) return false;
        Side side = undoLog.remove(undoLog.size() - 1);
        player(side).undo();
        changed();
        return true;
    }
}
