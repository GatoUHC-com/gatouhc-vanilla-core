package net.kryven.duels.combat;

import net.kyori.adventure.sound.Sound;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerHand;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.enchant.Enchantment;
import net.minestom.server.sound.SoundEvent;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Haltbarkeit wie Vanilla: Ruestung nimmt pro Treffer {@code max(1, Schaden/4)} Punkte, Waffen/Werkzeuge 1 bzw. 2,
 * Unbreaking spart Punkte (Ruestung {@code 0.6 + 0.4/(L+1)} Schadenschance, Werkzeug {@code 1/(L+1)}), bei 0 Rest
 * zerbricht das Teil. Minestom speichert das als {@code DAMAGE}/{@code MAX_DAMAGE}-Komponente.
 */
public final class Durability {

    private static final EquipmentSlot[] ARMOR = {EquipmentSlot.HELMET, EquipmentSlot.CHESTPLATE, EquipmentSlot.LEGGINGS, EquipmentSlot.BOOTS};

    private Durability() {}

    public static int max(ItemStack s) {
        if (s.isAir()) return 0;
        Integer m = s.get(DataComponents.MAX_DAMAGE);
        return m == null ? 0 : m;
    }

    public static int used(ItemStack s) {
        Integer d = s.get(DataComponents.DAMAGE);
        return d == null ? 0 : d;
    }

    public static boolean damageable(ItemStack s) {
        return max(s) > 0 && !s.has(DataComponents.UNBREAKABLE);
    }

    /** Zieht {@code amount} Punkte ab (mit Unbreaking-Wuerfeln); liefert AIR, wenn das Teil zerbricht. */
    static ItemStack damage(ItemStack s, int amount, boolean armor) {
        if (!damageable(s) || amount <= 0) return s;
        int unb = VanillaCombat.enchantLevel(s, Enchantment.UNBREAKING);
        int real = 0;
        var rnd = ThreadLocalRandom.current();
        for (int i = 0; i < amount; i++) {
            double chance = armor ? 0.6 + 0.4 / (unb + 1) : 1.0 / (unb + 1);
            if (unb == 0 || rnd.nextDouble() < chance) real++;
        }
        if (real == 0) return s;
        int now = used(s) + real;
        if (now >= max(s)) return ItemStack.AIR;
        return s.with(DataComponents.DAMAGE, now);
    }

    /** Ruestungsteile eines Lebewesens nehmen Schaden ab (Spieler im Survival). */
    static void armor(LivingEntity e, float rawDamage) {
        if (e instanceof Player p && p.getGameMode() != GameMode.SURVIVAL) return;
        int per = Math.max(1, (int) (rawDamage / 4f));
        for (EquipmentSlot slot : ARMOR) {
            ItemStack piece = e.getEquipment(slot);
            if (!damageable(piece)) continue;
            ItemStack next = damage(piece, per, true);
            if (next.isAir()) breakSound(e);
            e.setEquipment(slot, next);
        }
    }

    /** Item in der Haupthand. */
    static void held(Player p, int amount) {
        if (p.getGameMode() != GameMode.SURVIVAL) return;
        ItemStack s = p.getItemInMainHand();
        if (!damageable(s)) return;
        ItemStack next = damage(s, amount, false);
        if (next.isAir()) breakSound(p);
        p.setItemInHand(PlayerHand.MAIN, next);
    }

    /** Item in einer bestimmten Hand (Schild/Armbrust in der Nebenhand). */
    static void hand(Player p, PlayerHand hand, int amount) {
        if (p.getGameMode() != GameMode.SURVIVAL) return;
        ItemStack s = p.getItemInHand(hand);
        if (!damageable(s)) return;
        ItemStack next = damage(s, amount, false);
        if (next.isAir()) breakSound(p);
        p.setItemInHand(hand, next);
    }

    private static void breakSound(LivingEntity e) {
        if (e.getInstance() != null) {
            e.getInstance().playSound(Sound.sound(SoundEvent.ENTITY_ITEM_BREAK, Sound.Source.PLAYER, 0.8f, 0.8f + (float) Math.random() * 0.4f), e.getPosition());
        }
    }
}
