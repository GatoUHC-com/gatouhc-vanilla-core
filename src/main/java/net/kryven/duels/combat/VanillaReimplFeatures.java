package net.kryven.duels.combat;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerBlockBreakEvent;
import net.minestom.server.event.player.PlayerBlockInteractEvent;
import net.minestom.server.event.player.PlayerBlockPlaceEvent;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;

/**
 * Minestom 26.3 Vanilla-Reimplementation wichtiger Bloecke &amp; Items fuer authentisches Vanilla-PvP:
 * - Flint &amp; Steel / Fire Charge (Feuer legen)
 * - Tueren, Falltueren &amp; Zauntore (Oeffnen/Schliessen mit Sound)
 * - Schwamm (saugt Wasser im 5-Bloecke-Radius auf -> nasser Schwamm)
 * - Schleimblock (Vanilla-Bounce beim Landen)
 * - Fallende Bloecke (Sand, Kies, Amboss, Betonpulver fallen bei Luft darunter)
 * - Schere zerschneidet Cobwebs sofort
 */
public final class VanillaReimplFeatures {

    private static boolean installed;

    private VanillaReimplFeatures() {}

    public static void install() {
        if (installed) return;
        installed = true;
        var handler = MinecraftServer.getGlobalEventHandler();

        // 1) Interaktive Bloecke (Tueren, Trapdoors, Fence Gates) + Flint & Steel
        handler.addListener(PlayerBlockInteractEvent.class, e -> {
            if (e.isCancelled()) return;
            Player p = e.getPlayer();
            if (!VanillaCombat.canInteract.test(p)) return;
            Instance inst = p.getInstance();
            if (inst == null) return;
            Block b = e.getBlock();
            Point pos = e.getBlockPosition();
            ItemStack hand = p.getItemInHand(e.getHand());

            // Minecart / TNT Minecart auf Schienen platzieren (fuer Cart PvP!)
            if (hand != null && b.name().endsWith("rail") && isMinecart(hand.material())) {
                var cartType = minecartTypeOf(hand.material());
                var cart = new net.minestom.server.entity.Entity(cartType);
                cart.setInstance(inst, new Pos(pos.blockX() + 0.5, pos.blockY() + 0.06, pos.blockZ() + 0.5, p.getPosition().yaw(), 0f));
                if (hand.amount() <= 1) p.setItemInHand(e.getHand(), ItemStack.AIR);
                else p.setItemInHand(e.getHand(), hand.withAmount(hand.amount() - 1));
                playSound(inst, pos, "minecraft:block.metal.place", 0.8f, 1.0f);
                e.setCancelled(true);
                return;
            }

            // Flint & Steel / Fire Charge -> Feuer setzen
            if (hand != null && (hand.material() == Material.FLINT_AND_STEEL || hand.material() == Material.FIRE_CHARGE)) {
                Point target = pos.relative(e.getBlockFace());
                if (inst.getBlock(target).compare(Block.AIR)) {
                    inst.setBlock(target, Block.FIRE);
                    playSound(inst, target, "minecraft:item.flintandsteel.use", 1.0f, 1.0f);
                    if (hand.material() == Material.FIRE_CHARGE) {
                        p.setItemInHand(e.getHand(), hand.amount() <= 1 ? ItemStack.AIR : hand.withAmount(hand.amount() - 1));
                    }
                    e.setCancelled(true);
                    return;
                }
            }

            // Tueren, Trapdoors, Fence Gates, Lever & Buttons umschalten (ohne Eisen-Tuer/Trapdoor)
            String name = b.name();
            if (!name.contains("iron_") && (name.endsWith("_door") || name.endsWith("_trapdoor") || name.endsWith("_fence_gate"))) {
                String openProp = b.getProperty("open");
                if (openProp != null) {
                    boolean nowOpen = !"true".equals(openProp);
                    inst.setBlock(pos, b.withProperty("open", String.valueOf(nowOpen)));
                    playSound(inst, pos, nowOpen ? "minecraft:block.wooden_door.open" : "minecraft:block.wooden_door.close", 0.8f, 1.0f);
                    e.setCancelled(true);
                    return;
                }
            }
            if (name.equals("minecraft:lever") && b.getProperty("powered") != null) {
                boolean nowPow = !"true".equals(b.getProperty("powered"));
                inst.setBlock(pos, b.withProperty("powered", String.valueOf(nowPow)));
                playSound(inst, pos, "minecraft:block.lever.click", 0.6f, nowPow ? 0.6f : 0.5f);
                e.setCancelled(true);
                return;
            }
        });

        // 2) Vanilla Block-Rotation (Facing/Axis/Half) + Schwamm + Gravity-Bloecke
        handler.addListener(PlayerBlockPlaceEvent.class, e -> {
            if (e.isCancelled()) return;
            Instance inst = e.getInstance();
            Point pos = e.getBlockPosition();
            Block placed = applyVanillaPlacementState(e.getBlock(), e.getPlayer(), e.getBlockFace());
            if (placed != e.getBlock()) {
                e.setBlock(placed);
            }

            if (placed.compare(Block.SPONGE)) {
                int absorbed = 0;
                int bx = pos.blockX(), by = pos.blockY(), bz = pos.blockZ();
                for (int dx = -4; dx <= 4; dx++) {
                    for (int dy = -4; dy <= 4; dy++) {
                        for (int dz = -4; dz <= 4; dz++) {
                            if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > 6) continue;
                            if (inst.getBlock(bx + dx, by + dy, bz + dz).compare(Block.WATER)) {
                                inst.setBlock(bx + dx, by + dy, bz + dz, Block.AIR);
                                absorbed++;
                            }
                        }
                    }
                }
                if (absorbed > 0) {
                    e.setBlock(Block.WET_SPONGE);
                    playSound(inst, pos, "minecraft:block.sponge.absorb", 1.0f, 1.0f);
                }
                return;
            }

            // Fallende Bloecke (Sand, Red Sand, Gravel, Anvil)
            if (isGravityBlock(placed)) {
                int x = pos.blockX(), y = pos.blockY(), z = pos.blockZ();
                int targetY = y;
                while (targetY > -60 && inst.getBlock(x, targetY - 1, z).compare(Block.AIR)) {
                    targetY--;
                }
                if (targetY < y) {
                    e.setCancelled(true);
                    inst.setBlock(x, targetY, z, placed);
                    if (placed.name().contains("anvil")) {
                        playSound(inst, new Pos(x, targetY, z), "minecraft:block.anvil.land", 0.8f, 1.0f);
                    }
                }
            }
        });

        // 3) Schere zerschneidet Cobweb sofort
        handler.addListener(PlayerBlockBreakEvent.class, e -> {
            if (e.isCancelled()) return;
            if (e.getBlock().compare(Block.COBWEB) && e.getPlayer().getItemInMainHand().material() == Material.SHEARS) {
                playSound(e.getInstance(), e.getBlockPosition(), "minecraft:entity.sheep.shear", 0.8f, 1.2f);
            }
        });

        // 4) Schleimblock-Bounce beim Landen (wenn Spieler nicht sneakt)
        handler.addListener(PlayerMoveEvent.class, e -> {
            Player p = e.getPlayer();
            if (p.isSneaking() || p.getInstance() == null) return;
            if (!p.isOnGround() && e.isOnGround()) {
                Pos np = e.getNewPosition();
                Block below = p.getInstance().getBlock(np.blockX(), np.blockY() - 1, np.blockZ());
                if (below.compare(Block.SLIME_BLOCK)) {
                    double vy = Math.abs(p.getVelocity().y());
                    if (vy > 3.0) {
                        p.setVelocity(new Vec(p.getVelocity().x(), Math.min(20.0, vy * 0.85), p.getVelocity().z()));
                        playSound(p.getInstance(), np, "minecraft:block.slime_block.fall", 0.8f, 1.0f);
                    }
                }
            }
        });
        // 5) TNT Minecart Detonation bei Schlag (Cart PvP!)
        handler.addListener(net.minestom.server.event.entity.EntityAttackEvent.class, e -> {
            if (!(e.getEntity() instanceof Player attacker)) return;
            var target = e.getTarget();
            if (target.getEntityType() != net.minestom.server.entity.EntityType.TNT_MINECART || target.isRemoved()) return;
            Instance inst = target.getInstance();
            if (inst == null) return;
            Pos cp = target.getPosition();
            target.remove();
            playSound(inst, cp, "minecraft:entity.generic.explode", 1.2f, 1.0f);
            var pkt = new net.minestom.server.network.packet.server.play.ParticlePacket(
                    net.minestom.server.particle.Particle.EXPLOSION_EMITTER, false, false,
                    cp.x(), cp.y() + 0.5, cp.z(), 0.2f, 0.2f, 0.2f, 0f, 1);
            for (Player pl : inst.getPlayers()) pl.sendPacket(pkt);
            double rad = 4.5;
            for (Player victim : inst.getPlayers()) {
                double dist = victim.getPosition().distance(cp);
                if (dist > rad) continue;
                double f = 1.0 - (dist / rad);
                float dmg = (float) (22.0 * f);
                if (dmg > 0.5f) {
                    victim.damage(new net.minestom.server.entity.damage.Damage(
                            net.minestom.server.entity.damage.DamageType.PLAYER_EXPLOSION, attacker, attacker, cp, dmg));
                }
                Vec push = victim.getPosition().asVec().sub(cp.asVec());
                double len = Math.max(0.2, push.length());
                victim.setVelocity(push.div(len).mul(14.0 * f).withY(Math.max(4.5, 9.0 * f)));
            }
        });
    }

    private static boolean isMinecart(Material m) {
        return m == Material.TNT_MINECART || m == Material.MINECART
                || m == Material.CHEST_MINECART || m == Material.HOPPER_MINECART;
    }

    private static net.minestom.server.entity.EntityType minecartTypeOf(Material m) {
        if (m == Material.TNT_MINECART) return net.minestom.server.entity.EntityType.TNT_MINECART;
        if (m == Material.CHEST_MINECART) return net.minestom.server.entity.EntityType.CHEST_MINECART;
        if (m == Material.HOPPER_MINECART) return net.minestom.server.entity.EntityType.HOPPER_MINECART;
        return net.minestom.server.entity.EntityType.MINECART;
    }

    private static Block applyVanillaPlacementState(Block b, Player p, net.minestom.server.instance.block.BlockFace face) {
        try {
            // 1) Axis fuer Logs / Pillars / Hay Bale / Chain
            if (b.getProperty("axis") != null && face != null) {
                String axis = switch (face) {
                    case EAST, WEST -> "x";
                    case NORTH, SOUTH -> "z";
                    default -> "y";
                };
                b = b.withProperty("axis", axis);
            }
            // 2) Horizontal Facing (Stairs, Trapdoors, Doors, Chests, Furnaces, Anvils, Fence Gates, etc.)
            if (b.getProperty("facing") != null) {
                float yaw = ((p.getPosition().yaw() % 360f) + 360f) % 360f;
                // Opposite of player look direction (standard Vanilla facing for chests/furnaces/trapdoors/stairs)
                String opp = (yaw >= 315 || yaw < 45) ? "north"
                        : (yaw < 135) ? "east"
                        : (yaw < 225) ? "south" : "west";
                String same = (yaw >= 315 || yaw < 45) ? "south"
                        : (yaw < 135) ? "west"
                        : (yaw < 225) ? "north" : "east";
                String n = b.name();
                String dir = (n.endsWith("_stairs") || n.endsWith("_door") || n.endsWith("_fence_gate")) ? same : opp;
                b = b.withProperty("facing", dir);
            }
            // 3) Half (top/bottom fuer Trapdoors & Stairs)
            if (b.getProperty("half") != null && face != null) {
                if (face == net.minestom.server.instance.block.BlockFace.BOTTOM) {
                    b = b.withProperty("half", "top");
                } else if (face == net.minestom.server.instance.block.BlockFace.TOP) {
                    b = b.withProperty("half", "bottom");
                }
            }
        } catch (Exception ignored) { }
        return b;
    }

    private static boolean isGravityBlock(Block b) {
        String n = b.name();
        return n.endsWith("sand") || n.endsWith("gravel") || n.contains("anvil") || n.endsWith("concrete_powder");
    }

    private static void playSound(Instance inst, Point p, String key, float vol, float pitch) {
        Sound s = Sound.sound(Key.key(key), Sound.Source.BLOCK, vol, pitch);
        for (Player pl : inst.getPlayers()) pl.playSound(s, p.x(), p.y(), p.z());
    }
}
