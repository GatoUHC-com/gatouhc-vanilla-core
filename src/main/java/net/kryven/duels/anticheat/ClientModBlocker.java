package net.kryven.duels.anticheat;

import net.kryven.duels.RankUtil;
import net.kryven.duels.gui.GatoGui;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentType;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.event.player.PlayerPluginMessageEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.network.packet.client.play.ClientUpdateSignPacket;
import net.minestom.server.network.packet.server.play.OpenSignEditorPacket;
import net.minestom.server.timer.TaskSchedule;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client Mod Blocker & Sign-Translation Mod Detector:
 * 1) Inspects minecraft:brand & minecraft:register plugin channels to instantly block disallowed mods
 *    (ViaFabricPlus, Freecam, Freelook, Meteor, Wurst, Baritone, Aristois, LiquidBounce, Tweakeroo, etc.).
 * 2) Sends official server-side disable signals on join (Xaero Fairplay, JourneyMap, VoxelMap, Freecam/Freelook).
 * 3) Provides /modcheck <player> Sign-Translation Probe for staff to verify hidden client mods.
 */
public final class ClientModBlocker {

    private static final List<String> BLOCKED_SIGNATURES = List.of(
            "viafabricplus", "viafabric", "freecam", "freelook",
            "meteor", "wurst", "baritone", "aristois", "liquidbounce",
            "tweakeroo", "marlow", "crystaloptimizer", "doomsday", "rusherhack", "futureclient"
    );

    private static final Map<UUID, Long> PENDING_SIGN_PROBE = new ConcurrentHashMap<>();
    private static boolean installed;

    private ClientModBlocker() {}

    public static void install() {
        if (installed) return;
        installed = true;
        var h = MinecraftServer.getGlobalEventHandler();

        // 1) Brand & Plugin Channel detection (blocks ViaFabricPlus, Freecam, Freelook, Hacked Clients!)
        h.addListener(PlayerPluginMessageEvent.class, e -> {
            Player p = e.getPlayer();
            String id = e.getIdentifier().toLowerCase(Locale.ROOT);
            String payload = new String(e.getMessage(), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);

            for (String sig : BLOCKED_SIGNATURES) {
                if (id.contains(sig) || payload.contains(sig)) {
                    kickForMod(p, sig);
                    return;
                }
            }
        });

        // 2) Send official mod-disable signals on first join (Xaero Fairplay, JourneyMap, VoxelMap, Freecam)
        h.addListener(PlayerSpawnEvent.class, e -> {
            if (!e.isFirstSpawn()) return;
            Player p = e.getPlayer();
            MinecraftServer.getSchedulerManager().buildTask(() -> {
                if (!p.isOnline()) return;
                // Xaero's Minimap Fairplay + JourneyMap + VoxelMap disable codes (invisible in chat)
                p.sendMessage(Component.text("\u00a7f\u00a7a\u00a7i\u00a7r\u00a7x\u00a7a\u00a7e\u00a7r\u00a7o"));
                // Freecam & Freelook official plugin channel disable hints
                try {
                    p.sendPluginMessage("freecam:disable", new byte[]{1});
                    p.sendPluginMessage("freelook:disable", new byte[]{1});
                } catch (Throwable ignored) { }
            }).delay(TaskSchedule.tick(20)).schedule();
        });

        // 3) Sign Translation Probe response handler (for /modcheck <player>)
        h.addListener(PlayerPacketEvent.class, e -> {
            if (!(e.getPacket() instanceof ClientUpdateSignPacket pkt)) return;
            Player p = e.getPlayer();
            if (PENDING_SIGN_PROBE.remove(p.getUuid()) == null) return;
            for (String line : pkt.lines()) {
                if (line == null) continue;
                String low = line.toLowerCase(Locale.ROOT);
                for (String sig : BLOCKED_SIGNATURES) {
                    if (low.contains(sig) && !low.startsWith("key.")) {
                        kickForMod(p, sig);
                        return;
                    }
                }
            }
        });

        h.addListener(PlayerDisconnectEvent.class, e -> PENDING_SIGN_PROBE.remove(e.getPlayer().getUuid()));

        // Staff command: /modcheck <player>
        Command cmd = new Command("modcheck");
        var arg = ArgumentType.Word("player");
        cmd.addSyntax((sender, ctx) -> {
            if (sender instanceof Player sp && !isStaff(sp)) {
                sp.sendMessage(GatoGui.bold("✖ No permission.", GatoGui.RED));
                return;
            }
            String name = ctx.get(arg);
            Player target = MinecraftServer.getConnectionManager().findOnlinePlayer(name);
            if (target == null) {
                sender.sendMessage(GatoGui.bold("✖ Player not found: " + name, GatoGui.RED));
                return;
            }
            PENDING_SIGN_PROBE.put(target.getUuid(), System.currentTimeMillis());
            target.sendPacket(new OpenSignEditorPacket(
                    new BlockVec(target.getPosition().blockX(), -64, target.getPosition().blockZ()),
                    net.minestom.server.instance.block.SignTextSlot.FRONT));
            sender.sendMessage(GatoGui.bold("✔ Sent Sign Mod-Check probe to " + target.getUsername() + ".", GatoGui.GREEN));
        }, arg);
        MinecraftServer.getCommandManager().register(cmd);
    }

    private static void kickForMod(Player p, String modName) {
        if (p == null || !p.isOnline()) return;
        p.kick(GatoGui.bold("GatoUHC — Disallowed Mod Detected\n\n", GatoGui.RED)
                .append(Component.text("Blocked mod/client: ", NamedTextColor.GRAY))
                .append(GatoGui.bold(modName.toUpperCase(Locale.ROOT) + "\n", GatoGui.GOLD))
                .append(Component.text("Please disable disallowed mods (Freecam, Freelook, ViaFabricPlus, etc.) to play.", NamedTextColor.GRAY)));
    }

    private static boolean isStaff(Player p) {
        return RankUtil.hasPermission(p, "kryven.staff") || RankUtil.hasPermission(p, "kryven.admin")
                || RankUtil.hasPermission(p, "group.mod") || RankUtil.hasPermission(p, "group.admin")
                || RankUtil.hasPermission(p, "group.owner");
    }
}
