package net.kryven.duels.combat;

import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.EntityProjectile;
import net.minestom.server.entity.metadata.item.SplashPotionMeta;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/** Angriffe von Mobs (Pfeil, Wurftrank, Explosion), die auf dieselben Regeln wie die der Spieler aufbauen. */
public final class MobShots {

    private MobShots() {}

    /**
     * Skelett/Stray-Schuss wie Vanilla: Tempo 1,6 Bloecke/Tick, Zielhoehe 1/3 der Koerpergroesse, Hochhalten 0,2 * Abstand,
     * Streuung {@code 14 - 4 * Schwierigkeit} (Hard = 2). {@code slowTicks} &gt; 0: Stray-Pfeil mit Verlangsamung.
     */
    public static void arrow(LivingEntity shooter, LivingEntity target, double inaccuracy, int slowTicks) {
        var inst = shooter.getInstance();
        if (inst == null) return;
        var fs = io.github.togar2.pvp.feature.CombatFeatures.modernVanilla();
        var arrow = new io.github.togar2.pvp.entity.projectile.Arrow(shooter,
                fs.get(io.github.togar2.pvp.feature.FeatureType.EFFECT), fs.get(io.github.togar2.pvp.feature.FeatureType.ENCHANTMENT));
        Pos from = shooter.getPosition().add(0, shooter.getEyeHeight() - 0.1, 0);
        double dx = target.getPosition().x() - from.x();
        double dy = target.getPosition().y() + target.getBoundingBox().height() / 3.0 - from.y();
        double dz = target.getPosition().z() - from.z();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        arrow.shoot(dx, dy + horiz * 0.2, dz, 1.6, inaccuracy); // Vanilla: Hochhalten 0,2 * Abstand
        arrow.setInstance(inst, from).thenRun(() -> arrow.scheduleRemove(Duration.ofSeconds(30)));
    }

    /** Hexen-Wurf: Tempo 0,75 Bloecke/Tick, Streuung 8, wie Vanilla. */
    public static void splash(LivingEntity shooter, Point target, ItemStack potion) {
        var inst = shooter.getInstance();
        if (inst == null) return;
        var fs = io.github.togar2.pvp.feature.CombatFeatures.modernVanilla();
        var proj = new io.github.togar2.pvp.entity.projectile.ThrownPotion(shooter,
                fs.get(io.github.togar2.pvp.feature.FeatureType.EFFECT), false);
        proj.setItem(potion);
        Pos from = shooter.getPosition().add(0, shooter.getEyeHeight() - 0.1, 0);
        double dx = target.x() - from.x();
        double dy = target.y() + 0.9 - from.y();
        double dz = target.z() - from.z();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        proj.shoot(dx, dy + horiz * 0.2, dz, 0.75, 8.0);
        proj.setInstance(inst, from).thenRun(() -> proj.scheduleRemove(Duration.ofSeconds(10)));
    }

    /** Fertiger Trank-Item fuer {@link #splash} aus dem Typnamen ("harming", "poison" ...). */
    public static ItemStack splashItem(String type) {
        return ItemStack.of(Material.SPLASH_POTION).with(DataComponents.POTION_CONTENTS,
                new net.minestom.server.item.component.PotionContents(net.minestom.server.potion.PotionType.fromKey("minecraft:" + type)));
    }

    /** Creeper-Explosion (Staerke 3, mit Blockschaden). */
    public static void explode(LivingEntity creeper, float power) {
        var inst = creeper.getInstance();
        if (inst == null) return;
        var sup = io.github.togar2.pvp.feature.CombatFeatures.modernVanilla()
                .get(io.github.togar2.pvp.feature.FeatureType.EXPLOSION).getExplosionSupplier();
        if (sup != null && inst.getExplosionSupplier() == null) inst.setExplosionSupplier(sup);
        var p = creeper.getPosition().add(0, creeper.getBoundingBox().height() / 2, 0);
        inst.explode((float) p.x(), (float) p.y(), (float) p.z(), power);
        creeper.remove();
    }

    /** Nahkampftreffer eines Mobs: Schaden = sein Angriffs-Attribut (Hard x1,5), Rueckstoss weg vom Mob. */
    public static boolean melee(LivingEntity mob, Player victim) {
        double dmg = mob.getAttributeValue(net.minestom.server.entity.attribute.Attribute.ATTACK_DAMAGE);
        if (dmg <= 0) return false;
        double dx = mob.getPosition().x() - victim.getPosition().x(), dz = mob.getPosition().z() - victim.getPosition().z();
        VanillaCombat.mobHit(mob, victim, (float) dmg, dx, dz);
        return true;
    }

    /** Tod eines Mobs: Vanilla-Loot (Looting, Fire-Aspect-Garung, brennend) und Erfahrung (nur bei Spielerkill). */
    public static void drops(LivingEntity mob, net.minestom.server.entity.Entity killer, String lootKey, int xp) {
        var inst = mob.getInstance();
        if (inst == null) return;
        Player player = killer instanceof Player p ? p : null;
        ItemStack tool = player != null ? player.getItemInMainHand() : ItemStack.AIR;
        int looting = VanillaCombat.enchantLevel(tool, net.minestom.server.item.enchant.Enchantment.LOOTING);
        boolean smelts = VanillaCombat.enchantLevel(tool, net.minestom.server.item.enchant.Enchantment.FIRE_ASPECT) > 0;
        var ctx = LootTables.Ctx.entity(player != null, looting, mob.isOnFire(), smelts, 0);
        var rnd = ThreadLocalRandom.current();
        for (ItemStack st : LootTables.entityDrops(lootKey, ctx)) {
            var item = new net.minestom.server.entity.ItemEntity(st);
            item.setPickupDelay(Duration.ofMillis(500));
            item.setInstance(inst, mob.getPosition().add(0, 0.3, 0));
            item.setVelocity(new Vec((rnd.nextDouble() - 0.5) * 2, 3 + rnd.nextDouble() * 2, (rnd.nextDouble() - 0.5) * 2));
        }
        if (player != null && xp > 0) BlockBreaking.giveXp(player, xp);
    }
}
