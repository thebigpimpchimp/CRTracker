package com.crtracker.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Card names and elixir costs.
 *
 * Costs are from memory and Supercell rebalances often — if a cost is wrong, fix it here.
 * The id (e.g. "hog_rider") is also the file name used for screen-reading templates
 * (hog_rider.png).
 *
 * Mirror is special: its cost is (last card that player played) + 1, handled in Match.
 */
public final class CardDb {

    public static final class Card {
        public final String id;
        public final String name;
        public final int defaultCost;
        public int cost;
        /** Champion/Hero ability: costs elixir but is not a card in the cycle. */
        public final boolean ability;
        /** A card seen in a spectator slot (identity = slot); not in the picker. */
        boolean dynamic;
        private final String shortLabel;

        Card(String id, String name, int cost, boolean ability, String shortLabel) {
            this.id = id;
            this.name = name;
            this.cost = this.defaultCost = cost;
            this.ability = ability;
            this.shortLabel = shortLabel;
        }

        /** Short label for the overlay boxes. */
        public String shortName() {
            if (shortLabel != null) return shortLabel;
            return name.length() <= 9 ? name : name.substring(0, 8) + ".";
        }
    }

    public static final String MIRROR = "mirror";
    public static final String ABILITY_PREFIX = "ability_";

    // Match events that screen reading can recognise (not cards).
    public static final String EVENT_MATCH_START = "event_match_start";
    public static final String EVENT_DOUBLE = "event_double_elixir";
    public static final String EVENT_OVERTIME = "event_overtime";
    public static final String EVENT_TRIPLE = "event_triple_elixir";
    public static final String EVENT_MATCH_END = "event_match_end";
    /** Event id -> label, in the order shown when teaching. */
    public static final Map<String, String> EVENTS = new LinkedHashMap<>();

    private static final Map<String, Card> CARDS = new LinkedHashMap<>();
    private static final Map<String, String> ABILITY_OF = new java.util.HashMap<>();

    private static void c(String name, int cost) {
        String id = name.toLowerCase()
                .replace(".", "")
                .replace("-", "_")
                .replace(" ", "_");
        CARDS.put(id, new Card(id, name, cost, false, null));
    }

    /** Champion/Hero ability. Its id is "ability_" + the owning card's id. */
    private static void a(String ownerName, String abilityName, int cost) {
        String owner = ownerName.toLowerCase().replace(".", "").replace("-", "_").replace(" ", "_");
        String id = ABILITY_PREFIX + owner;
        String label = "⚡" + (abilityName.length() <= 8 ? abilityName : abilityName.substring(0, 7) + ".");
        CARDS.put(id, new Card(id, abilityName + " (" + ownerName + " ability)", cost, true, label));
        ABILITY_OF.put(owner, id);
    }

    static {
        // Troops
        c("Skeletons", 1); c("Ice Spirit", 1); c("Fire Spirit", 1); c("Electro Spirit", 1);
        c("Heal Spirit", 1);
        c("Goblins", 2); c("Spear Goblins", 2); c("Bomber", 2); c("Bats", 2);
        c("Ice Golem", 2); c("Wall Breakers", 2); c("Berserker", 2); c("Suspicious Bush", 2);
        c("Knight", 3); c("Archers", 3); c("Minions", 3); c("Skeleton Army", 3);
        c("Ice Wizard", 3); c("Guards", 3); c("Princess", 3); c("Miner", 3);
        c("Mega Minion", 3); c("Dart Goblin", 3); c("Goblin Gang", 3); c("Bandit", 3);
        c("Royal Ghost", 3); c("Skeleton Barrel", 3); c("Fisherman", 3); c("Firecracker", 3);
        c("Elixir Golem", 3); c("Little Prince", 3);
        c("Valkyrie", 4); c("Musketeer", 4); c("Baby Dragon", 4); c("Mini P.E.K.K.A", 4);
        c("Hog Rider", 4); c("Dark Prince", 4); c("Lumberjack", 4); c("Battle Ram", 4);
        c("Inferno Dragon", 4); c("Electro Wizard", 4); c("Hunter", 4); c("Night Witch", 4);
        c("Zappies", 4); c("Flying Machine", 4); c("Magic Archer", 4); c("Mighty Miner", 4);
        c("Battle Healer", 4); c("Skeleton King", 4); c("Golden Knight", 4);
        c("Skeleton Dragons", 4); c("Mother Witch", 4); c("Phoenix", 4);
        c("Goblin Demolisher", 4); c("Rune Giant", 4);
        c("Giant", 5); c("Balloon", 5); c("Witch", 5); c("Barbarians", 5); c("Prince", 5);
        c("Wizard", 5); c("Minion Horde", 5); c("Bowler", 5); c("Executioner", 5);
        c("Ram Rider", 5); c("Rascals", 5); c("Cannon Cart", 5); c("Royal Hogs", 5);
        c("Electro Dragon", 5); c("Archer Queen", 5); c("Monk", 5); c("Goblin Machine", 5);
        c("Goblinstein", 5);
        c("Giant Skeleton", 6); c("Royal Giant", 6); c("Sparky", 6); c("Elite Barbarians", 6);
        c("Goblin Giant", 6); c("Boss Bandit", 6);
        c("P.E.K.K.A", 7); c("Lava Hound", 7); c("Royal Recruits", 7); c("Mega Knight", 7);
        c("Electro Giant", 7);
        c("Barbarian King", 7);
        c("Golem", 8);
        c("Three Musketeers", 9);
        // Spells
        c("Zap", 2); c("Rage", 2); c("The Log", 2); c("Barbarian Barrel", 2);
        c("Giant Snowball", 2); c("Goblin Curse", 2);
        c("Arrows", 3); c("Goblin Barrel", 3); c("Tornado", 3); c("Clone", 3);
        c("Earthquake", 3); c("Royal Delivery", 3); c("Void", 3); c("Vines", 3);
        c("Fireball", 4); c("Freeze", 4); c("Poison", 4);
        c("Graveyard", 5);
        c("Rocket", 6); c("Lightning", 6);
        // Buildings
        c("Cannon", 3); c("Tombstone", 3);
        c("Mortar", 4); c("Bomb Tower", 4); c("Tesla", 4); c("Furnace", 4); c("Goblin Cage", 4);
        c("Goblin Drill", 4);
        c("Inferno Tower", 5); c("Goblin Hut", 5);
        c("Barbarian Hut", 6); c("Elixir Collector", 6); c("X-Bow", 6);
        // Mirror: cost resolved at play time
        CARDS.put(MIRROR, new Card(MIRROR, "Mirror", 0, false, null));

        // Champion abilities
        a("Archer Queen", "Cloaking Cape", 1);
        a("Golden Knight", "Dashing Dash", 1);
        a("Skeleton King", "Soul Summoning", 2);
        a("Mighty Miner", "Explosive Escape", 1);
        a("Monk", "Pensive Protection", 1);
        a("Little Prince", "Royal Rescue", 3);
        a("Goblinstein", "Lightning Link", 2);
        a("Boss Bandit", "Getaway Grenade", 1);
        a("Barbarian King", "Gauntlet Grab", 3);   // pre-release figure, check in game
        // Hero abilities (the Hero is the normal card, e.g. Hero Knight = Knight)
        a("Knight", "Triumphant Taunt", 2);
        a("Giant", "Heroic Hurl", 2);
        a("Mini P.E.K.K.A", "Breakfast Boost", 1);
        a("Musketeer", "Trusty Turret", 3);
        a("Ice Golem", "Snowstorm", 2);
        a("Wizard", "Fiery Flight", 1);

        EVENTS.put(EVENT_MATCH_START, "⏱ Match start");
        EVENTS.put(EVENT_DOUBLE, "⏱ Double elixir starts");
        EVENTS.put(EVENT_OVERTIME, "⏱ Overtime starts");
        EVENTS.put(EVENT_TRIPLE, "⏱ Triple elixir starts");
        EVENTS.put(EVENT_MATCH_END, "⏱ Match over");
    }

    public static boolean isAbility(String id) {
        Card c = CARDS.get(id);
        return c != null && c.ability;
    }

    public static boolean isEvent(String id) {
        return id != null && EVENTS.containsKey(id);
    }

    /** The ability id for a champion/hero card, or null. */
    public static String abilityOf(String cardId) {
        return ABILITY_OF.get(cardId);
    }

    /**
     * Applies cost changes typed by the user, e.g. "hog_rider=4, ability_knight=2".
     * Lines or commas both work. An unknown "ability_xxx" id adds a new ability.
     * Everything not mentioned goes back to its default cost. Returns problems found.
     */
    public static synchronized List<String> applyOverrides(String text) {
        for (Card c : CARDS.values()) if (!c.dynamic) c.cost = c.defaultCost;
        List<String> problems = new ArrayList<>();
        if (text == null) return problems;
        for (String part : text.split("[,\\n;]")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            int eq = p.indexOf('=');
            if (eq < 0) { problems.add(p); continue; }
            String id = p.substring(0, eq).trim().toLowerCase()
                    .replace(".", "").replace("-", "_").replace(" ", "_");
            int cost;
            try {
                cost = Integer.parseInt(p.substring(eq + 1).trim());
            } catch (NumberFormatException e) {
                problems.add(p);
                continue;
            }
            if (cost < 0 || cost > 10) { problems.add(p); continue; }
            Card c = CARDS.get(id);
            if (c != null) {
                c.cost = cost;
            } else if (id.startsWith(ABILITY_PREFIX) && id.length() > ABILITY_PREFIX.length()) {
                String owner = id.substring(ABILITY_PREFIX.length());
                String label = "⚡" + (owner.length() <= 8 ? owner : owner.substring(0, 7) + ".");
                CARDS.put(id, new Card(id, owner.replace("_", " ") + " ability", cost, true, label));
                if (exists(owner)) ABILITY_OF.put(owner, id);
            } else {
                problems.add(p);
            }
        }
        return problems;
    }

    private CardDb() {}

    public static Card get(String id) {
        return CARDS.get(id);
    }

    public static boolean exists(String id) {
        return CARDS.containsKey(id);
    }

    /**
     * A card read from the spectator rows: "r3" = red's 4th slot. The cost is filled in once
     * its badge has been read (0 until then, -1 if it couldn't be read).
     */
    public static synchronized Card dynamic(String id, String name, int cost) {
        Card c = CARDS.get(id);
        if (c == null || !c.dynamic) {
            c = new Card(id, name, Math.max(0, cost), false, name);
            c.dynamic = true;
            CARDS.put(id, c);
        }
        if (cost > 0) c.cost = cost;
        return c;
    }

    public static synchronized void clearDynamic() {
        CARDS.values().removeIf(c -> c.dynamic);
    }

    public static boolean isDynamic(String id) {
        Card c = CARDS.get(id);
        return c != null && c.dynamic;
    }

    /** All cards sorted by name, for the picker. */
    public static List<Card> all() {
        List<Card> list = new ArrayList<>();
        for (Card c : CARDS.values()) if (!c.dynamic) list.add(c);
        Collections.sort(list, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return list;
    }

    /**
     * Turns a template file name into a card, ability or event id, or null.
     * Accepts "Hog Rider.png", "hog_rider_2.png", and app-made "hog_rider__cw270_123.png".
     */
    public static String idFromFileName(String fileName) {
        String base = fileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        base = base.replaceAll("__cw\\d+.*$", "");
        String id = base.toLowerCase().replace(".", "").replace("-", "_").replace(" ", "_");
        if (exists(id) || isEvent(id)) return id;
        // allow "hog_rider_2" etc. for several templates of one card
        String trimmed = id.replaceAll("_\\d+$", "");
        return exists(trimmed) || isEvent(trimmed) ? trimmed : null;
    }

    /** Capture width a template was made at ("..__cw270..."), or 0 for a full-size crop. */
    public static int captureWidthFromFileName(String fileName) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("__cw(\\d+)").matcher(fileName);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }
}
