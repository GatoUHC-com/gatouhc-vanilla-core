package net.kryven.duels.combat;

import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.ItemEntity;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerBlockBreakEvent;
import net.minestom.server.event.player.PlayerStartDiggingEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.component.Tool;
import net.minestom.server.item.enchant.Enchantment;
import net.minestom.server.potion.PotionEffect;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Abbau-Zeiten und Block-Drops wie Vanilla (Survival), komplett aus den ECHTEN Spieldaten:
 * <ul>
 *   <li><b>Abbauzeit:</b> Haerte des Blocks (Registry) und die {@code tool}-Komponente des Items in der Hand (Tempo je
 *       Blocktyp, "richtig fuer Drops"); {@code requiresTool} der Registry entscheidet, ob ohne passendes Werkzeug gedroppt
 *       wird. Formel wie Vanilla: {@code Tempo / Haerte / (richtig ? 30 : 100)} Fortschritt pro Tick, Effizienz
 *       ({@code Stufe^2 + 1}, nur bei Tempo &gt; 1), Eile, Abbau-Muedigkeit, unter Wasser /5, in der Luft /5.</li>
 *   <li><b>Drops:</b> die Vanilla-Loot-Tabellen (siehe {@link LootTables}) inkl. Silk Touch, Fortune, Schere.</li>
 *   <li><b>XP:</b> Erze/Sculk/Spawner geben ohne Silk Touch Erfahrung wie im Spiel.</li>
 * </ul>
 * Minestom glaubt dem Client jeden Abbau sofort - hier wird die Zeit nachgerechnet und ein zu frueher Abbau abgelehnt.
 */
public final class BlockBreaking {

    private static final Map<UUID, Long> startTick = new ConcurrentHashMap<>();
    private static final Map<UUID, net.minestom.server.coordinate.Point> startPos = new ConcurrentHashMap<>();

    private BlockBreaking() {}

    public static void install() {
        var handler = MinecraftServer.getGlobalEventHandler();
        handler.addListener(PlayerStartDiggingEvent.class, e -> {
            startTick.put(e.getPlayer().getUuid(), System.currentTimeMillis() / 50);
            startPos.put(e.getPlayer().getUuid(), e.getBlockPosition());
        });
        handler.addListener(PlayerBlockBreakEvent.class, BlockBreaking::onBreak);
    }

    private static void onBreak(PlayerBlockBreakEvent event) {
        Player p = event.getPlayer();
        if (event.isCancelled() || p.getGameMode() != GameMode.SURVIVAL || !VanillaCombat.active.test(p)) return;
        Block block = event.getBlock();
        if (block.registry().hardness() < 0) { event.setCancelled(true); return; } // Bedrock & Co. unzerstoerbar

        ItemStack tool = p.getItemInMainHand();
        double ticks = breakTicks(p, block, tool);
        long started = startTick.getOrDefault(p.getUuid(), 0L);
        var sp = startPos.get(p.getUuid());
        long elapsed = System.currentTimeMillis() / 50 - started;
        boolean sameBlock = sp != null && sp.blockX() == event.getBlockPosition().blockX()
                && sp.blockY() == event.getBlockPosition().blockY() && sp.blockZ() == event.getBlockPosition().blockZ();
        // Toleranz fuer Ping/Tick-Raster: 70 % der Sollzeit reichen
        if (ticks > 1 && (!sameBlock || elapsed < ticks * 0.7)) {
            event.setCancelled(true);
            return;
        }
        spawnDrops(p, event.getInstance(), event.getBlockPosition(), block, tool);
    }

    // ------------------------------------------------------------------ Abbauzeit

    static boolean correctToolForDrops(Block block, ItemStack tool) {
        if (!block.registry().requiresTool()) return true;
        Tool t = tool.get(DataComponents.TOOL);
        return t != null && t.isCorrectForDrops(block);
    }

    static double breakTicks(Player p, Block block, ItemStack tool) {
        float hardness = block.registry().hardness();
        if (hardness <= 0) return 1;
        Tool t = tool.get(DataComponents.TOOL);
        double speed = t == null ? 1.0 : t.getSpeed(block);
        if (speed > 1.0) {
            int eff = VanillaCombat.enchantLevel(tool, Enchantment.EFFICIENCY);
            if (eff > 0) speed += eff * eff + 1;
        }
        int haste = VanillaCombat.effectAmp(p, PotionEffect.HASTE);
        if (haste >= 0) speed *= 1.0 + 0.2 * (haste + 1);
        int fatigue = VanillaCombat.effectAmp(p, PotionEffect.MINING_FATIGUE);
        if (fatigue >= 0) speed *= Math.pow(0.3, Math.min(fatigue + 1, 4));
        var inst = p.getInstance();
        if (inst != null && inst.getBlock(p.getPosition().add(0, p.getEyeHeight(), 0)).compare(Block.WATER)
                && VanillaCombat.enchantLevel(p.getEquipment(net.minestom.server.entity.EquipmentSlot.HELMET), Enchantment.AQUA_AFFINITY) == 0) speed /= 5.0;
        if (!p.isOnGround()) speed /= 5.0;

        double damage = speed / hardness / (correctToolForDrops(block, tool) ? 30.0 : 100.0);
        if (damage >= 1.0) return 1;
        return Math.ceil(1.0 / damage);
    }

    // ------------------------------------------------------------------ Drops

    private static void spawnDrops(Player p, Instance inst, net.minestom.server.coordinate.Point pos, Block block, ItemStack tool) {
        if (inst == null) return;
        // Geschuetzte / unzerstoerbare Map-Bloecke droppen niemals Items!
        if (net.kryven.duels.biome.FfaArenaRules.isProtected(inst, pos)) return;
        if (block.registry().hardness() < 0) return;

        // 1:1 Vanilla Cobweb-Drops: Schere/SilkTouch -> Cobweb, Schwert -> 1x String, sonst nichts!
        if (block.compare(Block.COBWEB)) {
            boolean silk = VanillaCombat.enchantLevel(tool, Enchantment.SILK_TOUCH) > 0;
            String tn = tool == null ? "" : tool.material().name();
            ItemStack drop = null;
            if (tn.endsWith("shears") || silk) {
                drop = ItemStack.of(net.minestom.server.item.Material.COBWEB, 1);
            } else if (tn.endsWith("_sword")) {
                drop = ItemStack.of(net.minestom.server.item.Material.STRING, 1);
            }
            if (drop != null) {
                var rnd = ThreadLocalRandom.current();
                ItemEntity item = new ItemEntity(drop);
                item.setPickupDelay(Duration.ofMillis(350));
                item.setInstance(inst, new Pos(pos.x() + 0.5, pos.y() + 0.5, pos.z() + 0.5));
                item.setVelocity(new Vec((rnd.nextDouble() - 0.5) * 2, 3 + rnd.nextDouble() * 2, (rnd.nextDouble() - 0.5) * 2));
            }
            return;
        }

        if (!correctToolForDrops(block, tool)) return; // ohne passendes Werkzeug nichts (Vanilla: hasCorrectToolForDrops)
        boolean silk = VanillaCombat.enchantLevel(tool, Enchantment.SILK_TOUCH) > 0;
        if (!silk) {
            int xp = xpFor(block.name().substring(block.name().indexOf(':') + 1));
            if (xp > 0) giveXp(p, xp);
        }
        var rnd = ThreadLocalRandom.current();
        for (ItemStack drop : LootTables.blockDrops(LootTables.Ctx.block(inst, pos, block, tool, 0f))) {
            ItemEntity item = new ItemEntity(drop);
            item.setPickupDelay(Duration.ofMillis(500));
            item.setInstance(inst, new Pos(pos.x() + 0.5, pos.y() + 0.5, pos.z() + 0.5));
            item.setVelocity(new Vec((rnd.nextDouble() - 0.5) * 2, 3 + rnd.nextDouble() * 2, (rnd.nextDouble() - 0.5) * 2));
        }
    }

    /** Erfahrung beim Abbau ohne Silk Touch (Wiki "Experience"): Erze, Sculk, Spawner. */
    private static int xpFor(String n) {
        var r = ThreadLocalRandom.current();
        if (n.endsWith("coal_ore")) return r.nextInt(3);
        if (n.endsWith("diamond_ore") || n.endsWith("emerald_ore")) return 3 + r.nextInt(5);
        if (n.endsWith("lapis_ore") || n.equals("nether_quartz_ore")) return 2 + r.nextInt(4);
        if (n.endsWith("redstone_ore")) return 1 + r.nextInt(5);
        if (n.equals("nether_gold_ore")) return r.nextInt(2);
        if (n.equals("spawner")) return 15 + r.nextInt(15) + r.nextInt(15);
        if (n.equals("sculk")) return 1;
        if (n.equals("sculk_catalyst") || n.equals("sculk_sensor") || n.equals("calibrated_sculk_sensor") || n.equals("sculk_shrieker")) return 5;
        return 0;
    }

    /** Vanilla-XP-Kurve: Punkte auf das aktuelle Level/den Balken addieren. */
    static void giveXp(Player p, int points) {
        int level = p.getLevel();
        float bar = p.getExp();
        float pts = points;
        while (pts > 0) {
            int need = level <= 15 ? 2 * level + 7 : level <= 30 ? 5 * level - 38 : 9 * level - 158;
            float left = (1f - bar) * need;
            if (pts >= left) { pts -= left; level++; bar = 0f; }
            else { bar += pts / need; pts = 0; }
        }
        p.setLevel(level);
        p.setExp(Math.min(0.999f, bar));
        p.playSound(net.kyori.adventure.sound.Sound.sound(net.minestom.server.sound.SoundEvent.ENTITY_EXPERIENCE_ORB_PICKUP,
                net.kyori.adventure.sound.Sound.Source.PLAYER, 0.3f, 0.8f + (float) Math.random() * 0.4f));
    }
}
