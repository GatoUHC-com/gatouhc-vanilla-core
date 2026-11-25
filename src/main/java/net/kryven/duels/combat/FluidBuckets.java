package net.kryven.duels.combat;

import io.github.togar2.fluids.FluidState;
import io.github.togar2.fluids.LavaFluid;
import io.github.togar2.fluids.MinestomFluids;
import io.github.togar2.fluids.WaterFluid;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerHand;
import net.minestom.server.event.player.PlayerBlockBreakEvent;
import net.minestom.server.event.player.PlayerBlockInteractEvent;
import net.minestom.server.event.player.PlayerBlockPlaceEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerUseItemEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.BlockFace;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.sound.SoundEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Wasser und Lava mit 1:1 Vanilla-Physik ueber {@code io.github.togar2.fluids}:
 * - Korrektes Platzieren (inkl. Ersetzen von Spinnweben/Gras/Schnee/fliessendem Fluid, niemals Ueberschreiben fester Bloecke)
 * - Korrektes Aufnehmen von Quellen (Strahl bis 5 Bloecke, auch durch Luft/fliessendes Fluid)
 * - Sofortiges Nachbar-Tick-Scheduling beim Platzieren, Aufnehmen, Abbauen und Bauen, damit Wasser/Lava
 *   wie in Vanilla fliesst, abfliesst, Spinnweben abbaut und mit Lava/Wasser zu Obsidian/Cobblestone/Basalt erstarrt.
 */
public final class FluidBuckets {

    private static final BlockFace[] ALL_FACES = {
            BlockFace.TOP, BlockFace.BOTTOM, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };
    private static final BlockFace[] SOLIDIFY_FACES = {
            BlockFace.TOP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };

    /** Verhindert Doppel-Ausloesung wenn Interact und UseItem im selben Tick feuern. */
    private static final Map<UUID, Long> LAST_BUCKET_TICK = new ConcurrentHashMap<>();

    private FluidBuckets() {}

    public static void install() {
        MinestomFluids.init();
        var handler = MinecraftServer.getGlobalEventHandler();
        handler.addChild(MinestomFluids.events());
        handler.addListener(PlayerBlockInteractEvent.class, FluidBuckets::onInteract);
        handler.addListener(PlayerUseItemEvent.class, FluidBuckets::onUseItem);
        handler.addListener(PlayerDisconnectEvent.class, e -> LAST_BUCKET_TICK.remove(e.getPlayer().getUuid()));

        handler.addListener(PlayerBlockBreakEvent.class, event -> {
            if (FluidState.isWaterlogged(event.getBlock())) {
                event.setResultBlock(Block.WATER);
                MinestomFluids.scheduleTick(event.getInstance(), event.getBlockPosition(), FluidState.of(Block.WATER));
            }
            // Nachbar-Fluessigkeiten sofort informieren, damit aufgestautes Wasser/Lava nachfliesst
            scheduleNeighbors(event.getInstance(), event.getBlockPosition());
        });

        handler.addListener(PlayerBlockPlaceEvent.class, event -> {
            BlockVec pos = event.getBlockPosition();
            Block original = event.getInstance().getBlock(pos);
            if (MinestomFluids.get(original) != MinestomFluids.EMPTY
                    && FluidState.isSource(original)
                    && FluidState.canBeWaterlogged(event.getBlock())) {
                event.setBlock(FluidState.setWaterlogged(event.getBlock(), true));
                MinestomFluids.scheduleTick(event.getInstance(), pos, FluidState.of(Block.WATER));
            }
            scheduleNeighbors(event.getInstance(), pos);
        });
    }

    private static boolean alreadyHandledThisTick(Player player, Instance instance) {
        long age = instance.getWorldAge();
        Long prev = LAST_BUCKET_TICK.get(player.getUuid());
        return prev != null && prev == age;
    }

    private static void markHandled(Player player, Instance instance) {
        LAST_BUCKET_TICK.put(player.getUuid(), instance.getWorldAge());
    }

    private static void onInteract(PlayerBlockInteractEvent event) {
        Player player = event.getPlayer();
        if (!VanillaCombat.active.test(player)) return;
        Instance instance = event.getInstance();
        Material material = player.getItemInHand(event.getHand()).material();
        if (material != Material.WATER_BUCKET && material != Material.LAVA_BUCKET && material != Material.BUCKET) return;
        if (alreadyHandledThisTick(player, instance)) {
            event.setBlockingItemUse(true);
            return;
        }

        BlockVec blockPosition = event.getBlockPosition();
        Block block = event.getBlock();
        var waterlog = MinestomFluids.getWaterlog(block);
        boolean creative = player.getGameMode() == GameMode.CREATIVE;

        if (material == Material.WATER_BUCKET) {
            BlockVec target;
            boolean canLogBlock = !player.isSneaking() && (
                    (waterlog != null && waterlog.canPlaceFluid(instance, blockPosition, block, MinestomFluids.WATER.getDefaultState()))
                            || isWaterloggableLeaves(block));
            if (canLogBlock) {
                target = blockPosition;
                if (net.kryven.duels.duel.UhcFfaArena.isSpawnProtectedBlock(instance, target)) {
                    event.setBlockingItemUse(true);
                    return;
                }
                if (WaterFluid.evaporates(instance)) {
                    WaterFluid.evaporate(instance, target);
                } else if (waterlog != null && waterlog.canPlaceFluid(instance, blockPosition, block, MinestomFluids.WATER.getDefaultState())) {
                    waterlog.placeFluid(instance, target, MinestomFluids.WATER.getDefaultState());
                    MinestomFluids.scheduleTick(instance, target, FluidState.of(Block.WATER));
                    scheduleNeighbors(instance, target);
                } else {
                    // Leaves waterlogging (1:1 Vanilla!)
                    instance.setBlock(target, block.withProperty("waterlogged", "true"));
                    MinestomFluids.scheduleTick(instance, target, FluidState.of(Block.WATER));
                    scheduleNeighbors(instance, target);
                }
            } else {
                target = isDirectlyReplaceable(block) ? blockPosition : blockPosition.relative(event.getBlockFace());
                if (net.kryven.duels.duel.UhcFfaArena.isSpawnProtectedBlock(instance, target)) {
                    event.setBlockingItemUse(true);
                    return;
                }
                if (!canReplaceWithFluid(instance.getBlock(target), Block.WATER)) return;
                if (WaterFluid.evaporates(instance)) {
                    WaterFluid.evaporate(instance, target);
                } else {
                    placeFluid(instance, target, Block.WATER);
                }
            }
            if (!creative) player.setItemInHand(event.getHand(), ItemStack.of(Material.BUCKET));
            instance.playSound(Sound.sound(SoundEvent.ITEM_BUCKET_EMPTY, Sound.Source.BLOCK, 1f, 1f),
                    target.blockX() + 0.5, target.blockY() + 0.5, target.blockZ() + 0.5);
            markHandled(player, instance);
            event.setBlockingItemUse(true);
        } else if (material == Material.LAVA_BUCKET) {
            BlockVec target = isDirectlyReplaceable(block) ? blockPosition : blockPosition.relative(event.getBlockFace());
            if (net.kryven.duels.duel.UhcFfaArena.isSpawnProtectedBlock(instance, target)) {
                event.setBlockingItemUse(true);
                return;
            }
            if (!canReplaceWithFluid(instance.getBlock(target), Block.LAVA)) return;
            placeFluid(instance, target, Block.LAVA);
            if (!creative) player.setItemInHand(event.getHand(), ItemStack.of(Material.BUCKET));
            instance.playSound(Sound.sound(SoundEvent.ITEM_BUCKET_EMPTY_LAVA, Sound.Source.BLOCK, 1f, 1f),
                    target.blockX() + 0.5, target.blockY() + 0.5, target.blockZ() + 0.5);
            markHandled(player, instance);
            event.setBlockingItemUse(true);
        } else { // Leerer Eimer: Quelle aufnehmen
            if ((waterlog != null && waterlog.canRemoveFluid(instance, blockPosition, FluidState.of(block)))
                    || isWaterloggedLeaves(block)) {
                instance.setBlock(blockPosition, block.withProperty("waterlogged", "false"));
                scheduleNeighbors(instance, blockPosition);
                if (!creative) player.setItemInHand(event.getHand(), ItemStack.of(Material.WATER_BUCKET));
                instance.playSound(Sound.sound(SoundEvent.ITEM_BUCKET_FILL, Sound.Source.BLOCK, 1f, 1f),
                        blockPosition.blockX() + 0.5, blockPosition.blockY() + 0.5, blockPosition.blockZ() + 0.5);
                markHandled(player, instance);
                event.setBlockingItemUse(true);
            } else if (block.liquid() && FluidState.isSource(block)) {
                pickupSource(player, event.getHand(), instance, blockPosition, block, creative);
                markHandled(player, instance);
                event.setBlockingItemUse(true);
            }
        }
    }

    /**
     * Eimer ohne Block-Ziel (z. B. Quelle durch Luft/fliessendes Fluid anvisieren oder Cobweb/Wasser treffen):
     * Vanilla-Strahl von den Augen bis 5.0 Bloecke.
     */
    private static void onUseItem(PlayerUseItemEvent event) {
        Player player = event.getPlayer();
        if (!VanillaCombat.active.test(player)) return;
        Instance inst = player.getInstance();
        if (inst == null) return;
        Material material = event.getItemStack().material();
        if (material != Material.BUCKET && material != Material.WATER_BUCKET && material != Material.LAVA_BUCKET) return;
        if (alreadyHandledThisTick(player, inst)) return;

        boolean creative = player.getGameMode() == GameMode.CREATIVE;
        var pos = player.getPosition();
        var dir = pos.direction();
        double ex = pos.x(), ey = pos.y() + 1.62, ez = pos.z();
        BlockVec lastAirOrFluid = null;
        BlockVec hitTarget = null;

        for (double t = 0.0; t <= 5.0; t += 0.08) {
            int x = (int) Math.floor(ex + dir.x() * t);
            int y = (int) Math.floor(ey + dir.y() * t);
            int z = (int) Math.floor(ez + dir.z() * t);
            Block b = inst.getBlock(x, y, z);
            BlockVec vec = new BlockVec(x, y, z);

            if (material == Material.BUCKET) {
                if ((b.compare(Block.WATER) || b.compare(Block.LAVA)) && FluidState.isSource(b)) {
                    pickupSource(player, event.getHand(), inst, vec, b, creative);
                    markHandled(player, inst);
                    return;
                }
                var wl = MinestomFluids.getWaterlog(b);
                if (wl != null && wl.canRemoveFluid(inst, vec, FluidState.of(b))) {
                    inst.setBlock(vec, FluidState.setWaterlogged(b, false));
                    scheduleNeighbors(inst, vec);
                    if (!creative) player.setItemInHand(event.getHand(), ItemStack.of(Material.WATER_BUCKET));
                    inst.playSound(Sound.sound(SoundEvent.ITEM_BUCKET_FILL, Sound.Source.BLOCK, 1f, 1f),
                            x + 0.5, y + 0.5, z + 0.5);
                    markHandled(player, inst);
                    return;
                }
                if (!b.air() && !b.liquid()) return;
            } else {
                if (b.air() || b.liquid()) {
                    lastAirOrFluid = vec;
                } else if (isDirectlyReplaceable(b)) {
                    hitTarget = vec;
                    break;
                } else {
                    hitTarget = lastAirOrFluid;
                    break;
                }
            }
        }

        if (material == Material.BUCKET || hitTarget == null) return;
        Block fluid = material == Material.LAVA_BUCKET ? Block.LAVA : Block.WATER;
        if (!canReplaceWithFluid(inst.getBlock(hitTarget), fluid)) return;

        if (material == Material.WATER_BUCKET && WaterFluid.evaporates(inst)) {
            WaterFluid.evaporate(inst, hitTarget);
        } else {
            placeFluid(inst, hitTarget, fluid);
        }
        if (!creative) player.setItemInHand(event.getHand(), ItemStack.of(Material.BUCKET));
        inst.playSound(Sound.sound(material == Material.LAVA_BUCKET ? SoundEvent.ITEM_BUCKET_EMPTY_LAVA : SoundEvent.ITEM_BUCKET_EMPTY,
                Sound.Source.BLOCK, 1f, 1f), hitTarget.blockX() + 0.5, hitTarget.blockY() + 0.5, hitTarget.blockZ() + 0.5);
        markHandled(player, inst);
    }

    private static void pickupSource(Player player, PlayerHand hand, Instance instance, BlockVec pos, Block block, boolean creative) {
        ItemStack bucket = FluidState.of(block).fluid().getBucket();
        if (!creative) player.setItemInHand(hand, bucket);
        instance.setBlock(pos, Block.AIR);
        scheduleNeighbors(instance, pos);
        instance.playSound(Sound.sound(block.compare(Block.LAVA) ? SoundEvent.ITEM_BUCKET_FILL_LAVA : SoundEvent.ITEM_BUCKET_FILL,
                Sound.Source.BLOCK, 1f, 1f), pos.blockX() + 0.5, pos.blockY() + 0.5, pos.blockZ() + 0.5);
    }

    private static boolean isWaterloggableLeaves(Block b) {
        return b != null && b.name().endsWith("_leaves") && "false".equals(b.getProperty("waterlogged"));
    }

    private static boolean isWaterloggedLeaves(Block b) {
        return b != null && b.name().endsWith("_leaves") && "true".equals(b.getProperty("waterlogged"));
    }

    /** Bloecke, die beim Rechtsklick mit einem Eimer direkt ersetzt werden (NICHT Cobweb — wie in Vanilla!). */
    private static boolean isDirectlyReplaceable(Block block) {
        if (block.air() || block.liquid()) return true;
        return block.compare(Block.SHORT_GRASS) || block.compare(Block.TALL_GRASS)
                || block.compare(Block.FERN) || block.compare(Block.LARGE_FERN)
                || block.compare(Block.DEAD_BUSH) || block.compare(Block.FIRE)
                || block.compare(Block.SOUL_FIRE) || block.compare(Block.SNOW)
                || block.compare(Block.VINE) || block.compare(Block.GLOW_LICHEN);
    }

    private static boolean canReplaceWithFluid(Block existing, Block fluid) {
        if (existing.air() || existing.liquid()) return true;
        if (existing.compare(Block.COBWEB)) return false; // Cobwebs werden nicht einfach durch Eimer-Klick ueberschrieben!
        if (isDirectlyReplaceable(existing)) return true;
        return !existing.solid() && !existing.compare(Block.LADDER)
                && !existing.compare(Block.SUGAR_CANE) && !existing.compare(Block.NETHER_PORTAL);
    }

    /**
     * Platziert eine Wasser-/Lava-Quelle mit echter Vanilla-Interaktion (Obsidian/Cobblestone/Basalt)
     * und plant sofort Fluid-Ticks fuer den Block selbst sowie alle 6 Nachbarn.
     */
    private static void placeFluid(Instance instance, BlockVec pos, Block fluid) {
        Block existing = instance.getBlock(pos);

        // Direkte Kollision im selben Block (z. B. Lava auf Wasser oder Wasser auf Lava)
        if (fluid.compare(Block.LAVA) && existing.compare(Block.WATER)) {
            instance.setBlock(pos, Block.OBSIDIAN);
            LavaFluid.fizz(instance, pos);
            scheduleNeighbors(instance, pos);
            return;
        }
        if (fluid.compare(Block.WATER) && existing.compare(Block.LAVA)) {
            Block solid = FluidState.isSource(existing) ? Block.OBSIDIAN : Block.COBBLESTONE;
            instance.setBlock(pos, solid);
            LavaFluid.fizz(instance, pos);
            scheduleNeighbors(instance, pos);
            return;
        }

        // Lava neben Wasser oder Blue Ice + Soul Soil -> sofort erstarren
        if (fluid.compare(Block.LAVA)) {
            boolean soil = instance.getBlock(pos.sub(0, 1, 0)).compare(Block.SOUL_SOIL);
            for (BlockFace face : SOLIDIFY_FACES) {
                Block adj = instance.getBlock(pos.relative(face));
                if (FluidState.of(adj).isWater()) {
                    instance.setBlock(pos, Block.OBSIDIAN);
                    LavaFluid.fizz(instance, pos);
                    scheduleNeighbors(instance, pos);
                    return;
                }
                if (soil && adj.compare(Block.BLUE_ICE)) {
                    instance.setBlock(pos, Block.BASALT);
                    LavaFluid.fizz(instance, pos);
                    scheduleNeighbors(instance, pos);
                    return;
                }
            }
        }

        // Quelle setzen & Fluid-Tick planen
        instance.setBlock(pos, fluid);
        MinestomFluids.scheduleTick(instance, pos, FluidState.of(fluid));

        // Wenn Wasser neben Lava gesetzt wird: Nachbar-Lava sofort erstarren lassen
        if (fluid.compare(Block.WATER)) {
            for (BlockFace face : ALL_FACES) {
                BlockVec adjPos = pos.relative(face);
                Block adj = instance.getBlock(adjPos);
                if (adj.compare(Block.LAVA)) {
                    Block solid = FluidState.isSource(adj) ? Block.OBSIDIAN : Block.COBBLESTONE;
                    instance.setBlock(adjPos, solid);
                    LavaFluid.fizz(instance, adjPos);
                }
            }
        }

        scheduleNeighbors(instance, pos);
    }

    private static void scheduleNeighbors(Instance instance, BlockVec center) {
        for (BlockFace face : ALL_FACES) {
            BlockVec neighborPos = center.relative(face);
            Block nb = instance.getBlock(neighborPos);
            FluidState state = FluidState.of(nb);
            if (!state.isEmpty()) {
                MinestomFluids.scheduleTick(instance, neighborPos, state);
            }
        }
    }
}
