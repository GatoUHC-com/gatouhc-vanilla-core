package net.kryven.duels.combat;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zaehler pro Spieler fuer die Match-Statistik (Schaden, Treffer, Totems, Traenke ...). Wird beim Matchstart
 * zurueckgesetzt ({@link #reset}) und beim Matchende vom MatchManager ausgelesen und in MySQL gespeichert.
 */
public final class CombatStats {

    public static final class Data {
        public volatile double dealt;
        public volatile double taken;
        public volatile int hits;
        public volatile int crits;
        public volatile int totemsPopped;
        public volatile int potsUsed;
        public volatile int arrowsShot;
        public volatile int arrowsHit;
        public volatile int blocksPlaced;
        public volatile int blocksBroken;
        public volatile int goldenApples;
        public volatile int shieldBlocks;
        public volatile int pearls;
        public volatile double longestCombo;
        public volatile int combo;
    }

    private static final Map<UUID, Data> ALL = new ConcurrentHashMap<>();

    private CombatStats() {}

    public static Data of(UUID id) {
        return ALL.computeIfAbsent(id, k -> new Data());
    }

    public static void reset(UUID id) {
        ALL.put(id, new Data());
    }

    /** Anzahl Trank-Items im Inventar (trinkbar + Wurf). */
    public static int potionCount(net.minestom.server.entity.Player p) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            var st = p.getInventory().getItemStack(i);
            String m = st.material().name();
            if (m.endsWith("potion")) n += st.amount();
        }
        return n;
    }

    public static void drop(UUID id) {
        ALL.remove(id);
    }
}
