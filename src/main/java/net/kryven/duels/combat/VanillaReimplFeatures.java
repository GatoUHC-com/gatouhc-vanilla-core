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

        // 0) 1:1 Vanilla ItemEntity Burning: Lava, Feuer, Soul Fire & Kaktus verbrennen gedroppte Items (Netherite bleibt feuerfest!)
        handler.addListener(net.minestom.server.event.instance.InstanceTickEvent.class, e -> {
            Instance inst = e.getInstance();
            if ((inst.getWorldAge() & 3L) != 0L) return; // alle 4 Ticks (5x/s) -> 0 Lag
            for (var ent : inst.getEntities()) {
                if (!(ent instanceof net.minestom.server.entity.ItemEntity item) || item.isRemoved()) continue;
                Pos ipos = item.getPosition();
                if (ipos.y() < inst.getCachedDimensionType().minY() - 8) {
                    item.remove();
                    continue;
                }
                Block at = inst.getBlock(ipos.blockX(), ipos.blockY(), ipos.blockZ());
                Block below = inst.getBlock(ipos.blockX(), (int) Math.floor(ipos.y() - 0.12), ipos.blockZ());
                boolean inFireOrLava = at.compare(Block.LAVA) || at.compare(Block.FIRE) || at.compare(Block.SOUL_FIRE)
                        || below.compare(Block.LAVA) || below.compare(Block.FIRE) || below.compare(Block.SOUL_FIRE);
                boolean inCactus = at.compare(Block.CACTUS) || below.compare(Block.CACTUS);
                if (!inFireOrLava && !inCactus) continue;

                String matName = item.getItemStack().material().name().toLowerCase(java.util.Locale.ROOT);
                boolean fireproof = matName.contains("netherite") || matName.contains("ancient_debris");
                if (inFireOrLava && fireproof) {
                    // Netherite schwimmt in Lava (1:1 Vanilla!)
                    if (at.compare(Block.LAVA)) {
                        item.setVelocity(new Vec(item.getVelocity().x() * 0.5, 2.2, item.getVelocity().z() * 0.5));
                    }
                    continue;
                }
                if (inFireOrLava) {
                    playSound(inst, ipos, "minecraft:entity.generic.burn", 0.45f, 1.8f);
                    item.sendPacketToViewers(new net.minestom.server.network.packet.server.play.ParticlePacket(
                            net.minestom.server.particle.Particle.SMOKE, false, false,
                            ipos.x(), ipos.y() + 0.15, ipos.z(),
                            0.12f, 0.12f, 0.12f, 0.02f, 6));
                }
                item.remove();
            }
        });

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

            // Minecart / TNT Minecart auf Schienen platzieren (fuer Cart PvP — erlaubt auch Stacking!)
            if (hand != null && b.name().endsWith("rail") && isMinecart(hand.material())) {
                var cartType = minecartTypeOf(hand.material());
                var cart = new net.minestom.server.entity.Entity(cartType);
                cart.setBoundingBox(0.98, 0.7, 0.98);
                cart.setHasPhysics(true);
                cart.setInstance(inst, new Pos(pos.blockX() + 0.5, pos.blockY() + 0.06, pos.blockZ() + 0.5, p.getPosition().yaw(), 0f));
                if (hand.amount() <= 1) p.setItemInHand(e.getHand(), ItemStack.AIR);
                else p.setItemInHand(e.getHand(), hand.withAmount(hand.amount() - 1));
                playSound(inst, pos, "minecraft:block.metal.place", 0.8f, 1.0f);
                // Falls auf der Schiene bereits Feuer/Lava ist -> sofortige Detonation (Cart PvP!)
                Block atCart = inst.getBlock(pos);
                Block aboveCart = inst.getBlock(pos.add(0, 1, 0));
                if (cartType == net.minestom.server.entity.EntityType.TNT_MINECART
                        && (atCart.compare(Block.FIRE) || atCart.compare(Block.LAVA) || aboveCart.compare(Block.FIRE) || aboveCart.compare(Block.LAVA))) {
                    detonateTntMinecart(cart, p, true);
                }
                e.setCancelled(true);
                return;
            }

            // Flint & Steel / Fire Charge -> Feuer setzen + TNT Minecarts auf demselben Block sofort sprengen!
            if (hand != null && (hand.material() == Material.FLINT_AND_STEEL || hand.material() == Material.FIRE_CHARGE)) {
                Point target = pos.relative(e.getBlockFace());
                boolean hitCart = false;
                for (var ent : inst.getNearbyEntities(new Pos(pos.blockX() + 0.5, pos.blockY() + 0.5, pos.blockZ() + 0.5), 1.6)) {
                    if (ent.getEntityType() == net.minestom.server.entity.EntityType.TNT_MINECART && !ent.isRemoved()) {
                        detonateTntMinecart(ent, p, true);
                        hitCart = true;
                        break;
                    }
                }
                if (hitCart) {
                    playSound(inst, pos, "minecraft:item.flintandsteel.use", 1.0f, 1.0f);
                    if (hand.material() == Material.FIRE_CHARGE) {
                        p.setItemInHand(e.getHand(), hand.amount() <= 1 ? ItemStack.AIR : hand.withAmount(hand.amount() - 1));
                    }
                    e.setCancelled(true);
                    return;
                }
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

        // 1.5) Vanilla Cobweb Knockback-Daempfung: wer im Cobweb steht, fliegt beim Hit NICHT einfach hindurch!
        handler.addListener(net.minestom.server.event.entity.EntityVelocityEvent.class, e -> {
            if (!(e.getEntity() instanceof Player p)) return;
            Instance inst = p.getInstance();
            if (inst == null) return;
            var pos = p.getPosition();
            if (inst.getBlock(pos).compare(Block.COBWEB) || inst.getBlock(pos.add(0, 0.9, 0)).compare(Block.COBWEB)) {
                var v = e.getVelocity();
                e.setVelocity(new net.minestom.server.coordinate.Vec(v.x() * 0.22, Math.min(v.y() * 0.12, 1.4), v.z() * 0.22));
            }
        });

        // 2) Schwamm + Gravity-Bloecke (Block-Rotation laeuft direkt ueber rocks.minestom.placement.Registrations!)
        handler.addListener(PlayerBlockPlaceEvent.class, e -> {
            if (e.isCancelled()) return;
            Instance inst = e.getInstance();
            Point pos = e.getBlockPosition();
            Block placed = e.getBlock();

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
        // 5) Vanilla TNT Minecart: Nahkampf-Schlag zerstoert/droppt das Cart (KEINE Explosion!),
        //    Explosion NUR durch brennenden Pfeil (Flame-Bogen in AbstractArrow), Feuer/Lava oder Explosionen!
        handler.addListener(net.minestom.server.event.entity.EntityAttackEvent.class, e -> {
            if (!(e.getEntity() instanceof Player attacker)) return;
            var target = e.getTarget();
            if (target.getEntityType() != net.minestom.server.entity.EntityType.TNT_MINECART || target.isRemoved()) return;
            if (!VanillaCombat.active.test(attacker)) return;
            Instance inst = target.getInstance();
            Pos pos = target.getPosition();
            target.remove();
            if (inst != null) {
                playSound(inst, pos, "minecraft:block.metal.break", 0.8f, 1.0f);
                if (attacker.getGameMode() != net.minestom.server.entity.GameMode.CREATIVE) {
                    var drop = new net.minestom.server.entity.ItemEntity(ItemStack.of(Material.TNT_MINECART));
                    drop.setPickupDelay(10, net.minestom.server.utils.time.TimeUnit.SERVER_TICK);
                    drop.setInstance(inst, pos.add(0, 0.2, 0));
                }
            }
        });
        handler.addListener(net.minestom.server.event.player.PlayerEntityInteractEvent.class, e -> {
            var target = e.getTarget();
            if (target.getEntityType() != net.minestom.server.entity.EntityType.TNT_MINECART || target.isRemoved()) return;
            ItemStack hand = e.getPlayer().getItemInHand(e.getHand());
            if (hand != null && (hand.material() == Material.FLINT_AND_STEEL || hand.material() == Material.FIRE_CHARGE)) {
                detonateTntMinecart(target, e.getPlayer(), true);
            }
        });
        handler.addListener(net.minestom.server.event.entity.EntityTickEvent.class, e -> {
            var ent = e.getEntity();
            if (ent.getEntityType() != net.minestom.server.entity.EntityType.TNT_MINECART || ent.isRemoved()) return;
            Instance inst = ent.getInstance();
            if (inst == null) return;
            Pos p = ent.getPosition();
            Block at = inst.getBlock(p.blockX(), p.blockY(), p.blockZ());
            if (at.compare(Block.FIRE) || at.compare(Block.SOUL_FIRE) || at.compare(Block.LAVA) || ent.getEntityMeta().isOnFire()) {
                detonateTntMinecart(ent, null, true);
            }
        });
    }

    /**
     * Echte Vanilla Cart-PvP Detonation ueber den VanillaExplosionSupplier:
     * Beruecksichtigt gestapelte TNT Minecarts (Kettenreaktion), Ruestung, Blast Protection, Schild, Totem & KB!
     */
    public static void detonateTntMinecart(net.minestom.server.entity.Entity cart, net.minestom.server.entity.Entity attacker, boolean chain) {
        if (cart == null || cart.isRemoved()) return;
        Instance inst = cart.getInstance();
        if (inst == null) return;
        Pos cp = cart.getPosition();
        cart.remove();

        // Gestapelte Nachbar-TNT-Minecarts (klassisches Cart-PvP-Stacking) mitzaehlen & entfernen
        int stacked = 0;
        if (chain) {
            for (var other : inst.getNearbyEntities(cp, 1.5)) {
                if (other != cart && other.getEntityType() == net.minestom.server.entity.EntityType.TNT_MINECART && !other.isRemoved()) {
                    other.remove();
                    stacked++;
                }
            }
        }
        float power = Math.min(7.5F, 4.0F + stacked * 0.75F);
        if (inst.getExplosionSupplier() == null) {
            inst.setExplosionSupplier(io.github.togar2.pvp.feature.CombatFeatures.modernVanilla()
                    .get(io.github.togar2.pvp.feature.FeatureType.EXPLOSION).getExplosionSupplier());
        }
        var data = net.kyori.adventure.nbt.CompoundBinaryTag.builder()
                .putBoolean("breakBlocks", true)
                .putBoolean("tntExplodes", true);
        if (attacker != null) {
            data.putString("causingEntity", attacker.getUuid().toString());
        }
        if (inst.getExplosionSupplier() instanceof io.github.togar2.pvp.feature.explosion.VanillaExplosionSupplier sup) {
            sup.createExplosion((float) cp.x(), (float) (cp.y() + 0.35), (float) cp.z(), power, data.build(), cart, attacker).apply(inst);
        } else {
            inst.explode((float) cp.x(), (float) (cp.y() + 0.35), (float) cp.z(), power, data.build());
        }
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
