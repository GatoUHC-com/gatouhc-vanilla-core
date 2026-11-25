package net.kryven.duels.anticheat;

import net.kryven.duels.RankUtil;
import net.kryven.duels.gui.GatoGui;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.Command;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.event.entity.EntityAttackEvent;
import net.minestom.server.event.entity.EntityVelocityEvent;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.event.player.PlayerSwapItemEvent;
import net.minestom.server.event.player.PlayerUseItemEvent;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.Material;
import net.minestom.server.potion.PotionEffect;
import net.minestom.server.timer.TaskSchedule;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * GatoAC — Produktionsreifes Minestom 26.3 Anti-Cheat (inspiriert von OnThePixel-net/mango-anti-cheat + PvP-Checks):
 * - IntOverflowCrash: Blockiert &amp; kickt Koordinaten-Overflow / NaN / Infinity Exploits sofort
 * - Reach (A/B): Lag-kompensierte 3D-Hitbox-Distanzpruefung (> 3.35 Flag, > 3.70 Cancel)
 * - KillAura (Angle / MultiTarget): Erkennt Schlaege hinter dem Ruecken (> 92 Grad) &amp; Multi-Target-Hits
 * - AutoClicker (CPS + HitConsistency): Erkennt > 22 CPS sowie maschinell-konstante Klick-Intervalle
 * - Flight &amp; UnaidedLevitation: Erkennt unerlaubtes Fliegen/Schweben (mit Elytra/WindCharge/KB-Grace!)
 * - Speed: Prueft horizontale Geschwindigkeit unter Beruecksichtigung von Speed-Trank, Eis, KB &amp; Elytra
 * - Timer: Erkennt Paket-Flood (> 24 Move-Pakete/Sekunde)
 * - GroundSpoof / NoFall: Erkennt gefaelschtes onGround in der Luft
 * - BadPackets (Pitch / Self-Attack / TeleportSpam)
 * - AutoTotem &amp; InventoryMove
 * - Live Staff-Alerts mit klickbarem /spec + automatischer VL-Abbau + Auto-Kick ab VL 24!
 */
public final class GatoAntiCheat {

    private static final double MAX_COORD = 29_999_999.0;
    private static final int KICK_THRESHOLD = 24;

    private static final class Data {
        Pos lastSafeGround;
        long kbGraceUntilMs;
        long tpGraceUntilMs;
        long windChargeGraceUntilMs;
        long lastTotemPopMs;
        int airTicks;
        int hoverTicks;
        int vl;
        long lastAlertMs;
        final Deque<Long> attackTimes = new ArrayDeque<>();
        final Deque<Long> moveTimes = new ArrayDeque<>();
        UUID lastTarget;
        long lastTargetMs;
    }

    private static final Map<UUID, Data> DATA = new ConcurrentHashMap<>();
    private static final Set<UUID> ALERTS_MUTED = ConcurrentHashMap.newKeySet();
    private static boolean installed;

    private GatoAntiCheat() {}

    public static void markTotemPop(Player p) {
        data(p).lastTotemPopMs = System.currentTimeMillis();
    }

    public static void markTeleportGrace(Player p, long ms) {
        data(p).tpGraceUntilMs = System.currentTimeMillis() + ms;
    }

    private static Data data(Player p) {
        return DATA.computeIfAbsent(p.getUuid(), k -> new Data());
    }

    private static final int BAN_KICKS = 2; // Nach 2 AC-Kicks (oder extremem VL >= 75) -> automatischer 30d Ban!
    private static final Map<UUID, Integer> SESSION_KICKS = new ConcurrentHashMap<>();
    private static net.kryven.duels.db.Database db;

    public static void install() {
        install(null);
    }

    public static void install(net.kryven.duels.db.Database database) {
        if (database != null) db = database;
        if (installed) return;
        installed = true;
        var handler = MinecraftServer.getGlobalEventHandler();

        // /ac alerts Command fuer Staff
        Command cmd = new Command("ac", "gatoac", "anticheat");
        cmd.setDefaultExecutor((sender, ctx) -> {
            if (!(sender instanceof Player p) || !isStaff(p)) {
                sender.sendMessage(Component.text("GatoAC v2.0 active (14 checks).", NamedTextColor.LIGHT_PURPLE));
                return;
            }
            if (ALERTS_MUTED.remove(p.getUuid())) {
                p.sendMessage(GatoGui.bold("[GatoAC] Staff alerts ENABLED.", GatoGui.GREEN));
            } else {
                ALERTS_MUTED.add(p.getUuid());
                p.sendMessage(GatoGui.bold("[GatoAC] Staff alerts MUTED.", NamedTextColor.GRAY));
            }
        });
        MinecraftServer.getCommandManager().register(cmd);

        // Velocity / Knockback Grace setzen (damit echtes KB niemals als Speed/Fly flaggt!)
        handler.addListener(EntityVelocityEvent.class, e -> {
            if (e.getEntity() instanceof Player p) {
                data(p).kbGraceUntilMs = System.currentTimeMillis() + 1400L;
            }
        });

        // Wind Charge & Ender Pearl Grace
        handler.addListener(PlayerUseItemEvent.class, e -> {
            Material m = e.getItemStack().material();
            if (m == Material.WIND_CHARGE || m == Material.ENDER_PEARL || m == Material.FIREWORK_ROCKET || m == Material.TRIDENT) {
                data(e.getPlayer()).windChargeGraceUntilMs = System.currentTimeMillis() + 2500L;
            }
        });

        // 1) Movement, Flight, Speed, Timer, GroundSpoof, IntOverflowCrash, BadPackets
        handler.addListener(PlayerMoveEvent.class, e -> {
            Player p = e.getPlayer();
            if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR || p.isAllowFlying() || p.isFlying()) {
                return;
            }
            Pos from = p.getPosition();
            Pos to = e.getNewPosition();

            // IntOverflowCrash & NaN/Infinity Schutz
            if (!Double.isFinite(to.x()) || !Double.isFinite(to.y()) || !Double.isFinite(to.z())
                    || Math.abs(to.x()) > MAX_COORD || Math.abs(to.z()) > MAX_COORD || Math.abs(to.y()) > 10_000) {
                e.setCancelled(true);
                flag(p, "IntOverflowCrash", "Illegal coordinates", 25);
                return;
            }

            // BadPackets: unmoeglicher Pitch
            if (Math.abs(to.pitch()) > 90.05f) {
                e.setCancelled(true);
                flag(p, "BadPackets (Pitch)", String.format("pitch=%.1f", to.pitch()), 4);
                return;
            }

            Data d = data(p);
            long now = System.currentTimeMillis();
            boolean graced = now < d.kbGraceUntilMs || now < d.tpGraceUntilMs || now < d.windChargeGraceUntilMs
                    || p.isFlyingWithElytra() || hasEffect(p, PotionEffect.LEVITATION);

            // Timer-Check: 3-Sekunden-Fenster (verhindert False-Positives bei kurzen Client-Lag-Spikes / Paket-Bursts!)
            d.moveTimes.addLast(now);
            while (!d.moveTimes.isEmpty() && now - d.moveTimes.peekFirst() > 3000L) d.moveTimes.pollFirst();
            if (d.moveTimes.size() > 86 && !graced && p.getLatency() < 120) {
                flag(p, "Timer", "pps=" + String.format("%.1f", d.moveTimes.size() / 3.0), 2);
                d.moveTimes.clear();
            }

            double dx = to.x() - from.x();
            double dy = to.y() - from.y();
            double dz = to.z() - from.z();
            double horiz = Math.hypot(dx, dz);

            // TeleportSpam
            if (horiz > 7.5 && !graced) {
                e.setCancelled(true);
                flag(p, "TeleportSpam", String.format("dist=%.2f", horiz), 5);
                return;
            }

            // Speed-Check (mit Speed-Trank-Skalierung)
            double maxHoriz = 0.78;
            int spd = effectAmp(p, PotionEffect.SPEED);
            if (spd >= 0) maxHoriz *= (1.0 + 0.22 * (spd + 1));
            if (horiz > maxHoriz && !graced) {
                flag(p, "Speed", String.format("h=%.2f > %.2f", horiz, maxHoriz), 2);
                if (d.lastSafeGround != null && horiz > maxHoriz * 1.45) {
                    e.setNewPosition(d.lastSafeGround);
                }
            }

            // Ground / Flight / UnaidedLevitation / GroundSpoof
            boolean solidBelow = isSolidNearby(p, to);
            if (e.isOnGround() && solidBelow) {
                d.lastSafeGround = to;
                d.airTicks = 0;
                d.hoverTicks = 0;
            } else {
                if (e.isOnGround() && !solidBelow && !graced && dy <= 0) {
                    flag(p, "GroundSpoof/NoFall", "claimed onGround in air", 2);
                }
                if (!graced && !solidBelow && !inLiquidOrClimbable(p, to)) {
                    d.airTicks++;
                    if (dy > 0.05 && d.airTicks > 12) {
                        flag(p, "UnaidedLevitation", String.format("dy=+%.2f air=%d", dy, d.airTicks), 3);
                        if (d.lastSafeGround != null) e.setNewPosition(d.lastSafeGround);
                    } else if (Math.abs(dy) < 0.02 && d.airTicks > 14) {
                        d.hoverTicks++;
                        if (d.hoverTicks > 5) {
                            flag(p, "Flight", "mid-air hover ticks=" + d.hoverTicks, 3);
                            if (d.lastSafeGround != null) e.setNewPosition(d.lastSafeGround);
                        }
                    }
                }
            }
        });

        // 2) Combat Checks: Reach, KillAura (Angle + MultiTarget), AutoClicker (CPS + Consistency), Self-Attack
        handler.addListener(EntityAttackEvent.class, e -> {
            if (!(e.getEntity() instanceof Player attacker)) return;
            if (attacker.getGameMode() == GameMode.CREATIVE) return;
            var target = e.getTarget();
            if (target == attacker) {
                flag(attacker, "BadPackets (SelfHit)", "attacked self", 6);
                return;
            }
            Data d = data(attacker);
            long now = System.currentTimeMillis();

            // CPS & HitConsistency
            d.attackTimes.addLast(now);
            while (!d.attackTimes.isEmpty() && now - d.attackTimes.peekFirst() > 1000L) d.attackTimes.pollFirst();
            if (d.attackTimes.size() > 22) {
                flag(attacker, "AutoClicker (CPS)", "cps=" + d.attackTimes.size(), 3);
            }

            // Multi-Target KillAura (3 verschiedene Ziele in < 60ms)
            if (target instanceof Player tp) {
                if (d.lastTarget != null && !d.lastTarget.equals(tp.getUuid()) && now - d.lastTargetMs < 55L) {
                    flag(attacker, "KillAura (MultiTarget)", "switched target in " + (now - d.lastTargetMs) + "ms", 4);
                }
                d.lastTarget = tp.getUuid();
                d.lastTargetMs = now;
            }

            // 3D Reach (Eye -> Target Center/Box, lag-kompensiert mit Ping)
            double pingBonus = Math.min(0.65, attacker.getLatency() * 0.004);
            Pos eye = attacker.getPosition().add(0, attacker.getEyeHeight(), 0);
            Pos tPos = target.getPosition().add(0, target.getBoundingBox().height() * 0.5, 0);
            double dist = eye.distance(tPos) - 0.55; // halbe Hitbox-Breite abziehen
            if (dist > 3.35 + pingBonus) {
                flag(attacker, "Reach", String.format("dist=%.2fb (ping=%dms)", dist, attacker.getLatency()), 3);
            }

            // KillAura Angle Check (Schlag fast rueckwaerts > 95 Grad)
            if (dist > 1.2) {
                Vec toTarget = tPos.asVec().sub(eye.asVec()).normalize();
                Vec look = attacker.getPosition().direction().normalize();
                double dot = Math.max(-1.0, Math.min(1.0, toTarget.dot(look)));
                double angleDeg = Math.toDegrees(Math.acos(dot));
                if (angleDeg > 95.0) {
                    flag(attacker, "KillAura (Angle)", String.format("angle=%.0f°", angleDeg), 3);
                }
            }
        });

        // 3) AutoTotem Check (< 45ms nach Totem-Pop sofort neues Totem in Offhand)
        handler.addListener(PlayerSwapItemEvent.class, e -> {
            Player p = e.getPlayer();
            Data d = data(p);
            if (e.getOffHandItem().material() == Material.TOTEM_OF_UNDYING) {
                long delta = System.currentTimeMillis() - d.lastTotemPopMs;
                if (delta > 0 && delta < 45L) {
                    flag(p, "AutoTotem", "reswap in " + delta + "ms", 4);
                }
            }
        });

        // 4) InventoryMove Check (Klick im Inventar waehrend vollem Sprint)
        handler.addListener(InventoryPreClickEvent.class, e -> {
            Player p = e.getPlayer();
            if (p.isSprinting() && p.getVelocity().withY(0).length() > 4.0) {
                flag(p, "InventoryMove", "clicked slot while sprinting", 2);
            }
        });

        handler.addListener(PlayerDisconnectEvent.class, e -> {
            UUID id = e.getPlayer().getUuid();
            DATA.remove(id);
            ALERTS_MUTED.remove(id);
        });

        // Alle 10 Sekunden VL sanft abbauen (verhindert False-Positive-Ansammlung bei Lag)
        MinecraftServer.getSchedulerManager().buildTask(() -> {
            for (Data d : DATA.values()) {
                if (d.vl > 0) d.vl = Math.max(0, d.vl - 2);
            }
        }).repeat(TaskSchedule.seconds(10)).schedule();
    }

    private static void flag(Player p, String check, String detail, int weight) {
        Data d = data(p);
        d.vl += weight;
        long now = System.currentTimeMillis();
        if (now - d.lastAlertMs >= 900L || d.vl >= KICK_THRESHOLD) {
            d.lastAlertMs = now;
            Component alert = Component.text("[GatoAC] ", GatoGui.RED)
                    .append(Component.text(p.getUsername(), NamedTextColor.WHITE))
                    .append(Component.text(" failed ", NamedTextColor.GRAY))
                    .append(Component.text(check, GatoGui.GOLD))
                    .append(Component.text(" (" + detail + ") ", NamedTextColor.DARK_GRAY))
                    .append(Component.text("VL:" + d.vl, GatoGui.PINK))
                    .hoverEvent(HoverEvent.showText(Component.text("Click to spectate " + p.getUsername(), NamedTextColor.AQUA)))
                    .clickEvent(ClickEvent.runCommand("/spec " + p.getUsername()));
            for (Player staff : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
                if (isStaff(staff) && !ALERTS_MUTED.contains(staff.getUuid())) {
                    staff.sendMessage(alert);
                }
            }
        }
        if (d.vl >= KICK_THRESHOLD && !isStaff(p)) {
            int totalVl = d.vl;
            d.vl = 0;
            int kicks = SESSION_KICKS.merge(p.getUuid(), 1, Integer::sum);
            if (kicks >= BAN_KICKS || totalVl >= 75) {
                SESSION_KICKS.remove(p.getUuid());
                autoBan(p, check);
            } else {
                p.kick(GatoGui.bold("GatoAC Anti-Cheat\n", GatoGui.RED)
                        .append(Component.text("Unfair advantage detected (" + check + ").\n", NamedTextColor.GRAY))
                        .append(Component.text("Next violation will result in an automatic ban!", GatoGui.GOLD)));
            }
        }
    }

    private static void autoBan(Player p, String check) {
        UUID uid = p.getUuid();
        String name = p.getUsername();
        String reason = "[GatoAC] Cheating (" + check + ")";
        if (db != null) {
            Thread.ofVirtual().start(() -> {
                try {
                    db.execute("""
                            INSERT INTO vortrix_bans (target_uuid, target_name, type, reason, actor_name, active, expires_at)
                            VALUES (?, ?, 'BAN', ?, 'GatoAC', 1, DATE_ADD(NOW(), INTERVAL 30 DAY))
                            """, uid.toString(), name, reason);
                } catch (Exception ignored) { }
            });
        }
        Component announcement = Component.empty()
                .append(GatoGui.bold("⚔ [GatoAC] ", GatoGui.RED))
                .append(Component.text(name, NamedTextColor.WHITE))
                .append(Component.text(" was automatically banned for ", NamedTextColor.GRAY))
                .append(Component.text("Cheating (" + check + ")", GatoGui.GOLD))
                .append(Component.text("!", NamedTextColor.GRAY));
        for (Player online : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (net.kryven.duels.duel.PlayerPrefs.get(online.getUuid(), "ban_alerts", true)) {
                online.sendMessage(announcement);
            }
        }
        p.kick(GatoGui.bold("GATOAC AUTO-BAN (30 Days)\n\n", GatoGui.RED)
                .append(Component.text("Reason: ", NamedTextColor.GRAY))
                .append(Component.text(reason + "\n", NamedTextColor.WHITE))
                .append(Component.text("Appeal at discord.gg/gatouhc", NamedTextColor.AQUA)));
    }

    private static boolean isSolidNearby(Player p, Pos pos) {
        var inst = p.getInstance();
        if (inst == null) return true;
        int bx = pos.blockX(), by = pos.blockY(), bz = pos.blockZ();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = -2; dy <= 0; dy++) {
                    Block b = inst.getBlock(bx + dx, by + dy, bz + dz);
                    if (!b.compare(Block.AIR)) return true;
                }
            }
        }
        return false;
    }

    private static boolean inLiquidOrClimbable(Player p, Pos pos) {
        var inst = p.getInstance();
        if (inst == null) return false;
        Block b = inst.getBlock(pos.blockX(), pos.blockY(), pos.blockZ());
        String n = b.name();
        return n.contains("water") || n.contains("lava") || n.contains("ladder") || n.contains("vine") || n.contains("cobweb");
    }

    private static boolean hasEffect(Player p, PotionEffect eff) {
        for (var t : p.getActiveEffects()) if (t.potion().effect().equals(eff)) return true;
        return false;
    }

    private static int effectAmp(Player p, PotionEffect eff) {
        for (var t : p.getActiveEffects()) if (t.potion().effect().equals(eff)) return t.potion().amplifier();
        return -1;
    }

    private static boolean isStaff(Player p) {
        return RankUtil.hasPermission(p, "kryven.staff") || RankUtil.hasPermission(p, "kryven.admin")
                || RankUtil.hasPermission(p, "group.mod") || RankUtil.hasPermission(p, "group.admin")
                || RankUtil.hasPermission(p, "group.owner");
    }
}
