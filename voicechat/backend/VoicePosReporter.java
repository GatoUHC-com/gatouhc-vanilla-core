package net.kryven.duels;

import net.kryven.duels.duel.PlayerPrefs;
import net.kryven.duels.duel.UhcFfaArena;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.timer.TaskSchedule;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.UUID;

/**
 * Meldet dem Proxy alle 4 Ticks (5x pro Sekunde) die Welt und Position jedes Spielers auf diesem Server
 * (Kanal kryven:voicepos). Respektiert die spielerspezifischen Voice-Chat-Einstellungen fuer Lobby, UHC FFA &amp; Duels.
 * Format: Welt-UUID (2 long), x, y, z (3 double), voiceAllowed (1 boolean).
 */
public final class VoicePosReporter {

    public static final String CHANNEL = "kryven:voicepos";
    private static volatile UUID lobbyWorldUuid;

    private VoicePosReporter() {}

    public static void setLobbyWorld(UUID uuid) {
        lobbyWorldUuid = uuid;
    }

    public static void install() {
        MinecraftServer.getSchedulerManager().buildTask(VoicePosReporter::tick)
                .repeat(TaskSchedule.tick(4)).schedule();
    }

    private static boolean isVoiceEnabledForPlayer(Player p, UUID world) {
        String pref;
        if (UhcFfaArena.isInUhcFfa(p)) {
            pref = PlayerPrefs.getStr(p.getUuid(), "vc_uhcffa", "Everyone");
        } else if (lobbyWorldUuid != null && lobbyWorldUuid.equals(world)) {
            pref = PlayerPrefs.getStr(p.getUuid(), "vc_lobby", "Everyone");
        } else {
            pref = PlayerPrefs.getStr(p.getUuid(), "vc_duels", "Everyone");
        }
        return !"No One".equalsIgnoreCase(pref);
    }

    private static void tick() {
        for (Player p : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            var inst = p.getInstance();
            if (inst == null) continue;
            var pos = p.getPosition();
            UUID world = inst.getUuid();
            boolean allowed = isVoiceEnabledForPlayer(p, world);
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream(41);
                DataOutputStream o = new DataOutputStream(bo);
                o.writeLong(world.getMostSignificantBits());
                o.writeLong(world.getLeastSignificantBits());
                o.writeDouble(pos.x());
                o.writeDouble(pos.y());
                o.writeDouble(pos.z());
                o.writeBoolean(allowed);
                o.flush();
                p.sendPluginMessage(CHANNEL, bo.toByteArray());
            } catch (IOException ignored) {
                // kann nicht passieren (ByteArrayOutputStream) - der Tick laeuft weiter
            }
        }
    }
}
