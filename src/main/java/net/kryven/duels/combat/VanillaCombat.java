package net.kryven.duels.combat;

import io.github.togar2.pvp.MinestomPvP;
import io.github.togar2.pvp.events.FinalDamageEvent;
import io.github.togar2.pvp.events.PrepareAttackEvent;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.damage.Damage;
import net.minestom.server.entity.damage.DamageType;
import net.minestom.server.event.item.PickupItemEvent;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.component.EnchantmentList;
import net.minestom.server.item.enchant.Enchantment;
import net.minestom.server.registry.RegistryKey;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Duels-Anbindung an die Kampf-Bibliothek {@code io.github.togar2.pvp} (vibenilla/pvp, Apache-2.0, siehe
 * {@code resources/licenses}). WARUM: Das fruehere Eigenbau-System (Wiki-Formeln von Hand) fuehlte sich falsch an; die
 * Bibliothek bildet Schaden, Cooldown, Knockback, Schild, Bogen/Armbrust, Traenke, Totem, Kristalle/Anker/TNT, Mace und
 * Speere nach dem Vanilla-Code nach. Diese Klasse haelt nur noch die Klammer zum Rest der Duels:
 * Match-Gate (wer darf wen schlagen), Interaktions-Sperre, natuerliche Regeneration und Kampfstatistik.
 */
public final class VanillaCombat {

    /** Servereinstellung "Schwierigkeit" fuer Mob-Schaden: HARD = 1.5. */
    public static final double DIFFICULTY_SCALE = 1.5;

    /** Match-/FFA-Manager melden hier, ob ein Spieler gerade im Kampf ist. */
    public static volatile Predicate<Player> active = p -> false;
    /** Natuerliche Regeneration an/aus (UHC = aus). */
    public static volatile Predicate<Player> naturalRegen = p -> true;
    /** Darf der Spieler gerade Gegenstaende aufheben/benutzen (nicht in Vorbereitung/ausgeschieden). */
    public static volatile Predicate<Player> canInteract = p -> true;

    private static final List<BiPredicate<Player, Entity>> GATES = new CopyOnWriteArrayList<>();
    private static boolean installed;

    private VanillaCombat() {}

    public static void addAttackGate(BiPredicate<Player, Entity> gate) {
        GATES.add(gate);
    }

    private static boolean mayAttack(Player attacker, Entity target) {
        for (var g : GATES) if (g.test(attacker, target)) return true;
        return false;
    }

    public static int enchantLevel(ItemStack item, RegistryKey<Enchantment> ench) {
        EnchantmentList list = item.get(DataComponents.ENCHANTMENTS);
        return list == null ? 0 : list.level(ench);
    }

    public static int effectAmp(LivingEntity e, net.minestom.server.potion.PotionEffect effect) {
        for (var t : e.getActiveEffects()) if (t.potion().effect().equals(effect)) return t.potion().amplifier();
        return -1;
    }

    public static void install() {
        if (installed) return;
        installed = true;
        var handler = MinecraftServer.getGlobalEventHandler();
        MinestomPvP.init();
        var pvp = MinestomPvP.events();
        // Angriffe nur, wenn ein Match/FFA das erlaubt (Lobby, Vorbereitung, ausgeschieden: kein Schlag)
        pvp.addListener(PrepareAttackEvent.class, e -> {
            if (e.getEntity() instanceof Player p && !mayAttack(p, e.getTarget())) e.setCancelled(true);
        });
        // Attribute Swapping (1.21+ Vanilla PvP): beim schnellen Slot-Wechsel kurz vor/bei einem Hit
        // werden die Verzauberungen/Attribute der neuen Waffe (Breach/Sharpness/Knockback) sauber uebernommen
        var lastSwap = new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();
        handler.addListener(net.minestom.server.event.player.PlayerChangeHeldSlotEvent.class, e -> {
            lastSwap.put(e.getPlayer().getUuid(), System.currentTimeMillis());
        });
        pvp.addListener(FinalDamageEvent.class, e -> {
            if (e.isCancelled()) return;
            if (e.getDamage().getAttacker() instanceof Player ap && e.getEntity() instanceof LivingEntity victim && ap != victim) {
                Long swapTs = lastSwap.get(ap.getUuid());
                if (swapTs != null && System.currentTimeMillis() - swapTs <= 120L) {
                    ItemStack held = ap.getItemInMainHand();
                    int breach = enchantLevel(held, Enchantment.BREACH);
                    if (breach > 0) {
                        // Breach durchdringt 15% Ruestung pro Level beim Attribute-Swap
                        e.getDamage().setAmount(e.getDamage().getAmount() * (1.0f + 0.12f * breach));
                    }
                    int sharp = enchantLevel(held, Enchantment.SHARPNESS);
                    if (sharp > 0 && held.material().name().endsWith("_axe")) {
                        e.getDamage().setAmount(e.getDamage().getAmount() + 0.5f * sharp);
                    }
                }
            }
            float amount = e.getDamage().getAmount();
            if (e.getEntity() instanceof Player vp) {
                CombatStats.of(vp.getUuid()).taken += amount;
                if (e.getDamage().getAttacker() instanceof Player ap && ap != vp) {
                    var as = CombatStats.of(ap.getUuid());
                    as.dealt += amount;
                    as.hits++;
                    as.combo++;
                    if (as.combo > as.longestCombo) as.longestCombo = as.combo;
                    CombatStats.of(vp.getUuid()).combo = 0;
                }
            }
        });
        pvp.addListener(io.github.togar2.pvp.events.PlayerRegenerateEvent.class, e -> {
            if (!naturalRegen.test(e.getPlayer())) e.setCancelled(true);
        });
        handler.addChild(pvp);
        handler.addListener(PickupItemEvent.class, e -> {
            if (!(e.getLivingEntity() instanceof Player p) || !canInteract.test(p)) {
                e.setCancelled(true);
                return;
            }
            if (!p.getInventory().addItemStack(e.getItemStack())) {
                e.setCancelled(true);
            }
        });
        FluidBuckets.install(); // Fluessigkeiten: vibenilla/fluids 1:1 (io.github.togar2.fluids), Eimer siehe FluidBuckets
        BlockBreaking.install();
        VanillaReimplFeatures.install(); // Vanilla-Bloecke/Items (Flint&Steel, Tueren, Schwamm, Slime-Bounce, Gravity)
    }

    /** Frueher der eigene Nahkampf - jetzt macht das die Bibliothek ueber EntityAttackEvent. */
    public static void melee(Player attacker, LivingEntity target) {}

    /** Mob-Treffer auf einen Spieler (Hard: x1.5); Ruestung/Knockback rechnet die Bibliothek im Schadenspfad. */
    public static void mobHit(LivingEntity mob, Player victim, float amount, double dirX, double dirZ) {
        victim.damage(new Damage(DamageType.MOB_ATTACK, mob, mob, mob.getPosition(), (float) (amount * DIFFICULTY_SCALE)));
    }

    public static void resetFall(Player p) {}

    /** Prueft, ob der Spieler im Hauptinventar (Slots 0..35) Platz fuer das aufzuhebende Item hat. */
    private static boolean hasInventorySpace(Player p, net.minestom.server.item.ItemStack incoming) {
        if (incoming == null || incoming.isAir()) return false;
        int maxStack = incoming.maxStackSize();
        var inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            var slot = inv.getItemStack(i);
            if (slot.isAir()) return true;
            if (slot.amount() < maxStack && slot.isSimilar(incoming)) return true;
        }
        return false;
    }

    /** Spieler-Zustand vor/nach einem Match zuruecksetzen. */
    public static void reset(Player p) {
        p.setFireTicks(0);
        p.setAdditionalHearts(0f);
        p.setFood(20);
        p.setFoodSaturation(5f);
        p.getEntityMeta().setAirTicks(300);
        for (var t : List.copyOf(p.getActiveEffects())) p.removeEffect(t.potion().effect());
    }
}
