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
        public final int cost;

        Card(String id, String name, int cost) {
            this.id = id;
            this.name = name;
            this.cost = cost;
        }

        /** Short label for the overlay boxes. */
        public String shortName() {
            return name.length() <= 9 ? name : name.substring(0, 8) + ".";
        }
    }

    public static final String MIRROR = "mirror";

    private static final Map<String, Card> CARDS = new LinkedHashMap<>();

    private static void c(String name, int cost) {
        String id = name.toLowerCase()
                .replace(".", "")
                .replace("-", "_")
                .replace(" ", "_");
        CARDS.put(id, new Card(id, name, cost));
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
        CARDS.put(MIRROR, new Card(MIRROR, "Mirror", 0));
    }

    private CardDb() {}

    public static Card get(String id) {
        return CARDS.get(id);
    }

    public static boolean exists(String id) {
        return CARDS.containsKey(id);
    }

    /** All cards sorted by name, for the picker. */
    public static List<Card> all() {
        List<Card> list = new ArrayList<>(CARDS.values());
        Collections.sort(list, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return list;
    }

    /** Turns a file name such as "Hog Rider.png" or "hog_rider.png" into a card id, or null. */
    public static String idFromFileName(String fileName) {
        String base = fileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        String id = base.toLowerCase().replace(".", "").replace("-", "_").replace(" ", "_");
        // allow "hog_rider_2" etc. for several templates of one card
        if (exists(id)) return id;
        String trimmed = id.replaceAll("_\\d+$", "");
        return exists(trimmed) ? trimmed : null;
    }
}
