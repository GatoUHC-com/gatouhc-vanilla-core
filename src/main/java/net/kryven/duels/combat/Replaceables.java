package net.kryven.duels.combat;

import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.rule.BlockPlacementRule;

/**
 * Vanilla: wer einen Block auf Gras, Farn, hohes Gras, Schnee-Schicht usw. platziert, ERSETZT die Pflanze (der neue Block
 * landet an ihrer Stelle). Minestom setzt den Block sonst daneben, weil diese Bloecke keine Platzierungsregel haben, die
 * "selbst ersetzbar" meldet. Hier bekommt jeder ersetzbare Nicht-Fluessigkeits-Block ohne eigene Regel eine solche.
 */
public final class Replaceables {

    private Replaceables() {}

    public static void install() {
        var manager = MinecraftServer.getBlockManager();
        int n = 0;
        for (Block b : Block.values()) {
            if (b.air() || b.liquid() || !b.registry().isReplaceable()) continue;
            if (manager.getBlockPlacementRule(b) != null) continue;
            manager.registerBlockPlacementRule(new BlockPlacementRule(b) {
                @Override
                public Block blockPlace(PlacementState state) {
                    return block;
                }

                @Override
                public boolean isSelfReplaceable(Replacement replacement) {
                    return true;
                }
            });
            n++;
        }
        System.out.println("[Replaceables] " + n + " ersetzbare Bloecke registriert");
    }
}
