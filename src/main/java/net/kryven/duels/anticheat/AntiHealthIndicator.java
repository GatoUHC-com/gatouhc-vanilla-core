package net.kryven.duels.anticheat;

import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerPacketOutEvent;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;

import java.util.HashMap;
import java.util.Map;

/**
 * Anti-Health-Indicator:
 * Spoofs the LivingEntity health metadata (index 9) of all OTHER players to 1.0f (0.5 hearts)
 * whenever sent to a client (preserving 0.0f for death animations).
 * Completely breaks Health Indicator mods (ToroHealth, Neat, DamageIndicators, Lunar/Badlion Health Bars)
 * while keeping the player's own HP bar 100% accurate.
 */
public final class AntiHealthIndicator {

    private static final int HEALTH_META_INDEX = 9;
    private static final ThreadLocal<Boolean> SENDING_SPOOF = ThreadLocal.withInitial(() -> false);
    private static boolean installed;

    private AntiHealthIndicator() {}

    public static void install() {
        if (installed) return;
        installed = true;

        MinecraftServer.getGlobalEventHandler().addListener(PlayerPacketOutEvent.class, e -> {
            if (Boolean.TRUE.equals(SENDING_SPOOF.get())) return;
            if (!(e.getPacket() instanceof EntityMetaDataPacket pkt)) return;
            Player viewer = e.getPlayer();
            if (pkt.entityId() == viewer.getEntityId()) return; // Never spoof the player's own health!

            var entries = pkt.entries();
            if (entries == null || !entries.containsKey(HEALTH_META_INDEX)) return;

            Metadata.Entry<?> hpEntry = entries.get(HEALTH_META_INDEX);
            if (hpEntry == null || !(hpEntry.value() instanceof Float hp)) return;
            if (hp <= 0.0f) return; // Preserve death state (0.0f)

            // Only spoof for other Player entities (not mobs/creepers with HP display)
            var inst = viewer.getInstance();
            if (inst == null) return;
            var ent = inst.getEntityById(pkt.entityId());
            if (!(ent instanceof Player)) return;

            Map<Integer, Metadata.Entry<?>> spoofed = new HashMap<>(entries);
            spoofed.put(HEALTH_META_INDEX, Metadata.Float(1.0f));
            e.setCancelled(true);
            SENDING_SPOOF.set(true);
            try {
                viewer.sendPacket(new EntityMetaDataPacket(pkt.entityId(), spoofed));
            } finally {
                SENDING_SPOOF.set(false);
            }
        });
    }
}
