package net.kryven.duels.combat;

import net.kryven.duels.gui.ChestMenu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerBlockInteractEvent;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Basis-Crafting ohne Raster: Rechtsklick auf eine Werkbank oeffnet eine Rezeptliste (Holz, Stein, Eisen, Gold, Diamant -
 * Planken, Stoecke, Werkbank, Werkzeuge, Ruestung u. a.). Klick = einmal herstellen, wenn die Zutaten im Inventar liegen
 * (gruen = herstellbar). Bewusst eine Liste statt des 3x3-Fensters: Minestom hat keine Crafting-Logik, und Klicks laufen
 * hier ohnehin ueber die ChestMenu-Pakete.
 */
public final class Crafting {

    private record Ing(String label, Predicate<Material> test, int count) {
        Ing with(int n) { return new Ing(label, test, n); }
    }

    private record Recipe(Material result, int amount, List<Ing> ings) {}

    private static final List<Recipe> RECIPES = new ArrayList<>();

    private static Ing of(String label, Predicate<Material> test) {
        return new Ing(label, test, 0);
    }

    private static Predicate<Material> is(String... names) {
        return m -> {
            String n = m.name().substring(m.name().indexOf(':') + 1);
            for (String s : names) if (n.equals(s)) return true;
            return false;
        };
    }

    static {
        String[] woods = {"oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak"};
        for (String w : woods) {
            Material planks = Material.fromKey("minecraft:" + w + "_planks");
            if (planks == null) continue;
            add(planks, 4, of(w + " log", is(w + "_log", w + "_wood", "stripped_" + w + "_log", "stripped_" + w + "_wood")).with(1));
        }
        Ing plank = of("planks", m -> m.name().endsWith("_planks"));
        Ing stick = of("stick", is("stick"));
        Ing cobble = of("cobblestone", is("cobblestone", "cobbled_deepslate", "blackstone"));
        Ing iron = of("iron ingot", is("iron_ingot"));
        add(Material.STICK, 4, plank.with(2));
        add(Material.CRAFTING_TABLE, 1, plank.with(4));
        add(Material.CHEST, 1, plank.with(8));
        add(Material.BOWL, 4, plank.with(3));
        add(Material.FURNACE, 1, cobble.with(8));
        add(Material.TORCH, 4, of("coal", is("coal", "charcoal")).with(1), stick.with(1));
        add(Material.BOW, 1, stick.with(3), of("string", is("string")).with(3));
        add(Material.ARROW, 4, of("flint", is("flint")).with(1), stick.with(1), of("feather", is("feather")).with(1));
        add(Material.SHIELD, 1, plank.with(6), iron.with(1));
        add(Material.BUCKET, 1, iron.with(3));
        add(Material.SHEARS, 1, iron.with(2));
        add(Material.FLINT_AND_STEEL, 1, iron.with(1), of("flint", is("flint")).with(1));
        add(Material.GOLDEN_APPLE, 1, of("gold ingot", is("gold_ingot")).with(8), of("apple", is("apple")).with(1));
        add(Material.TNT, 1, of("gunpowder", is("gunpowder")).with(5), of("sand", is("sand", "red_sand")).with(4));
        add(Material.STONE_BRICKS, 4, of("stone", is("stone")).with(4));
        add(Material.COBBLESTONE_STAIRS, 4, of("cobblestone", is("cobblestone")).with(6));
        add(Material.COBBLESTONE_SLAB, 6, of("cobblestone", is("cobblestone")).with(3));
        String[][] tiers = {{"wooden", "planks"}, {"stone", "cobblestone"}, {"copper", "copper_ingot"}, {"iron", "iron_ingot"}, {"golden", "gold_ingot"}, {"diamond", "diamond"}};
        for (String[] t : tiers) {
            Ing mat = t[0].equals("wooden") ? plank : t[0].equals("stone") ? cobble : of(t[1].replace('_', ' '), is(t[1]));
            tool(t[0] + "_sword", mat.with(2), stick.with(1));
            tool(t[0] + "_pickaxe", mat.with(3), stick.with(2));
            tool(t[0] + "_axe", mat.with(3), stick.with(2));
            tool(t[0] + "_shovel", mat.with(1), stick.with(2));
            tool(t[0] + "_hoe", mat.with(2), stick.with(2));
            if (!t[0].equals("wooden") && !t[0].equals("stone")) {
                tool(t[0] + "_helmet", mat.with(5));
                tool(t[0] + "_chestplate", mat.with(8));
                tool(t[0] + "_leggings", mat.with(7));
                tool(t[0] + "_boots", mat.with(4));
            }
        }
        // Speere (alle Stufen), Armbrust, Kristall, Anker, Schmiede-Upgrades u. a. - Kampf-/Bau-relevante Rezepte
        for (String[] t : tiers) {
            Ing mat = t[0].equals("wooden") ? plank : t[0].equals("stone") ? cobble : of(t[1].replace('_', ' '), is(t[1]));
            tool(t[0] + "_spear", mat.with(2), stick.with(1));
        }
        Ing string = of("string", is("string"));
        Ing gold = of("gold ingot", is("gold_ingot"));
        Ing diamond = of("diamond", is("diamond"));
        Ing glass = of("glass", is("glass"));
        Ing obsidian = of("obsidian", is("obsidian"));
        Ing ingot = of("netherite ingot", is("netherite_ingot"));
        Ing redstone = of("redstone", is("redstone"));
        Ing gunpowder = of("gunpowder", is("gunpowder"));
        add(Material.CROSSBOW, 1, stick.with(3), string.with(2), iron.with(1), of("tripwire hook", is("tripwire_hook")).with(1));
        add(Material.TRIPWIRE_HOOK, 2, iron.with(1), stick.with(1), plank.with(1));
        add(Material.END_CRYSTAL, 1, glass.with(7), of("ender eye", is("ender_eye")).with(1), of("ghast tear", is("ghast_tear")).with(1));
        add(Material.RESPAWN_ANCHOR, 1, of("crying obsidian", is("crying_obsidian")).with(6), of("glowstone", is("glowstone")).with(3));
        add(Material.GLOWSTONE, 1, of("glowstone dust", is("glowstone_dust")).with(4));
        add(Material.ANVIL, 1, of("iron block", is("iron_block")).with(3), iron.with(4));
        add(Material.ENCHANTING_TABLE, 1, obsidian.with(4), diamond.with(2), of("book", is("book")).with(1));
        add(Material.BOOK, 1, of("paper", is("paper")).with(3), leather().with(1));
        add(Material.PAPER, 3, of("sugar cane", is("sugar_cane")).with(3));
        add(Material.GLASS_BOTTLE, 3, glass.with(3));
        add(Material.BREWING_STAND, 1, of("blaze rod", is("blaze_rod")).with(1), cobble.with(3));
        add(Material.LADDER, 3, stick.with(7));
        add(Material.BREAD, 1, of("wheat", is("wheat")).with(3));
        add(Material.GOLDEN_CARROT, 1, gold.with(8), of("carrot", is("carrot")).with(1));
        add(Material.ENDER_EYE, 1, of("ender pearl", is("ender_pearl")).with(1), of("blaze powder", is("blaze_powder")).with(1));
        add(Material.BLAZE_POWDER, 2, of("blaze rod", is("blaze_rod")).with(1));
        add(Material.FIRE_CHARGE, 3, of("blaze powder", is("blaze_powder")).with(1), gunpowder.with(1), of("coal", is("coal", "charcoal")).with(1));
        add(Material.IRON_BLOCK, 1, iron.with(9));
        add(Material.GOLD_BLOCK, 1, gold.with(9));
        add(Material.DIAMOND_BLOCK, 1, diamond.with(9));
        add(Material.IRON_INGOT, 9, of("iron block", is("iron_block")).with(1));
        add(Material.GOLD_INGOT, 9, of("gold block", is("gold_block")).with(1));
        add(Material.DIAMOND, 9, of("diamond block", is("diamond_block")).with(1));
        add(Material.NETHERITE_INGOT, 1, of("netherite scrap", is("netherite_scrap")).with(4), gold.with(4));
        add(Material.PISTON, 1, plank.with(3), cobble.with(4), iron.with(1), redstone.with(1));
        add(Material.LEVER, 1, stick.with(1), cobble.with(1));
        add(Material.HAY_BLOCK, 1, of("wheat", is("wheat")).with(9));
        add(Material.GLASS_PANE, 16, glass.with(6));
        add(Material.SLIME_BLOCK, 1, of("slime ball", is("slime_ball")).with(9));
        add(Material.HONEY_BLOCK, 1, of("honey bottle", is("honey_bottle")).with(4));
        add(Material.OAK_DOOR, 3, plank.with(6));
        add(Material.OAK_FENCE, 3, plank.with(4), stick.with(2));
        add(Material.OAK_TRAPDOOR, 2, plank.with(6));
        add(Material.WHITE_BED, 1, of("wool", m -> m.name().endsWith("_wool")).with(3), plank.with(3));
        add(Material.MINECART, 1, iron.with(5));
        add(Material.RAIL, 16, iron.with(6), stick.with(1));
        add(Material.POWERED_RAIL, 6, gold.with(6), stick.with(1), redstone.with(1));
        add(Material.DETECTOR_RAIL, 6, iron.with(6), redstone.with(1));
        add(Material.ACTIVATOR_RAIL, 6, iron.with(6), stick.with(2), redstone.with(1));
        add(Material.TNT_MINECART, 1, of("tnt", is("tnt")).with(1), of("minecart", is("minecart")).with(1));
        add(Material.FISHING_ROD, 1, stick.with(3), string.with(2));
        add(Material.WHITE_WOOL, 1, string.with(4));
        add(Material.FIREWORK_ROCKET, 3, of("paper", is("paper")).with(1), gunpowder.with(1));
        add(Material.OAK_BOAT, 1, plank.with(5));
        add(Material.STICKY_PISTON, 1, of("piston", is("piston")).with(1), of("slime ball", is("slime_ball")).with(1));
        add(Material.REDSTONE_TORCH, 1, redstone.with(1), stick.with(1));
        add(Material.REPEATER, 1, redstone.with(1), of("redstone torch", is("redstone_torch")).with(2), of("stone", is("stone")).with(3));
        add(Material.HOPPER, 1, iron.with(5), of("chest", is("chest")).with(1));
        add(Material.DISPENSER, 1, cobble.with(7), of("bow", is("bow")).with(1), redstone.with(1));
        add(Material.DROPPER, 1, cobble.with(7), redstone.with(1));
        add(Material.SMITHING_TABLE, 1, iron.with(2), plank.with(4));
        add(Material.GRINDSTONE, 1, stick.with(2), of("stone slab", is("stone_slab")).with(1), plank.with(2));
        add(Material.STONECUTTER, 1, iron.with(1), of("stone", is("stone")).with(3));
        add(Material.CAMPFIRE, 1, stick.with(3), of("coal", is("coal", "charcoal")).with(1), plank.with(3));
        add(Material.COBBLESTONE_WALL, 6, cobble.with(6));
        add(Material.STONE_SLAB, 6, of("stone", is("stone")).with(3));
        add(Material.STONE_STAIRS, 4, of("stone", is("stone")).with(6));
        add(Material.MACE, 1, of("heavy core", is("heavy_core")).with(1), of("breeze rod", is("breeze_rod")).with(1));
        add(Material.WIND_CHARGE, 4, of("breeze rod", is("breeze_rod")).with(1));
        for (String part : new String[]{"sword", "pickaxe", "axe", "shovel", "hoe", "helmet", "chestplate", "leggings", "boots", "spear"}) {
            Material res = Material.fromKey("minecraft:netherite_" + part);
            if (res != null) add(res, 1, of("diamond " + part, is("diamond_" + part)).with(1), ingot.with(1));
        }
        Ing leather = of("leather", is("leather"));
        tool("leather_helmet", leather.with(5));
        tool("leather_chestplate", leather.with(8));
        tool("leather_leggings", leather.with(7));
        tool("leather_boots", leather.with(4));
    }

    private static Ing leather() {
        return of("leather", is("leather"));
    }

    private Crafting() {}

    private static void add(Material result, int amount, Ing... ings) {
        RECIPES.add(new Recipe(result, amount, List.of(ings)));
    }

    private static void tool(String key, Ing... ings) {
        Material m = Material.fromKey("minecraft:" + key);
        if (m != null) add(m, 1, ings);
    }

    public static void install() {
        MinecraftServer.getGlobalEventHandler().addListener(PlayerBlockInteractEvent.class, e -> {
            if (e.getHand() != net.minestom.server.entity.PlayerHand.MAIN) return;
            if (e.getPlayer().isSneaking()) return;
            if (!e.getBlock().name().equals("minecraft:crafting_table")) return;
            e.setBlockingItemUse(true);
            e.setCancelled(true);
            new Menu(0).open(e.getPlayer());
        });
    }

    private static int count(Player p, Predicate<Material> test) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getItemStack(i);
            if (!s.isAir() && test.test(s.material())) n += s.amount();
        }
        return n;
    }

    private static boolean canCraft(Player p, Recipe r) {
        for (Ing i : r.ings) if (count(p, i.test) < i.count) return false;
        return true;
    }

    private static void take(Player p, Ing ing) {
        int left = ing.count;
        for (int i = 0; i < 36 && left > 0; i++) {
            ItemStack s = p.getInventory().getItemStack(i);
            if (s.isAir() || !ing.test.test(s.material())) continue;
            int t = Math.min(left, s.amount());
            p.getInventory().setItemStack(i, t == s.amount() ? ItemStack.AIR : s.withAmount(s.amount() - t));
            left -= t;
        }
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static final class Menu extends ChestMenu {
        private static final int PAGE = 36;
        private final int page;

        Menu(int page) { this.page = page; }

        private List<Recipe> sorted(Player p) {
            List<Recipe> craftable = new ArrayList<>();
            List<Recipe> other = new ArrayList<>();
            for (Recipe r : RECIPES) (canCraft(p, r) ? craftable : other).add(r);
            craftable.addAll(other);
            return craftable;
        }

        @Override
        protected int dialogColumns() { return 4; }

        @Override
        protected Inventory build(Player p) {
            Inventory inv = new Inventory(InventoryType.CHEST_6_ROW, Component.text("Crafting", NamedTextColor.GOLD));
            List<Recipe> all = sorted(p);
            for (int i = 0; i < PAGE; i++) {
                int idx = page * PAGE + i;
                if (idx >= all.size()) break;
                Recipe r = all.get(idx);
                boolean ok = canCraft(p, r);
                List<Component> lore = new ArrayList<>();
                for (Ing ing : r.ings) {
                    int have = count(p, ing.test);
                    lore.add(line((have >= ing.count ? "✔ " : "✘ ") + ing.count + "x " + ing.label + " (" + have + ")",
                            have >= ing.count ? NamedTextColor.GREEN : NamedTextColor.RED));
                }
                lore.add(line(ok ? "Click to craft" : "Missing ingredients", NamedTextColor.GRAY));
                inv.setItemStack(i, glow(ItemStack.of(r.result, r.amount).withLore(lore), ok));
            }
            // Erster ARROW-Slot = Schliessen-Button im Dialog-Modus
            inv.setItemStack(45, ItemStack.of(Material.ARROW).withCustomName(line("Close", NamedTextColor.RED)));
            if (page > 0) inv.setItemStack(48, ItemStack.of(Material.SPECTRAL_ARROW).withCustomName(line("Previous page", NamedTextColor.YELLOW)));
            if ((page + 1) * PAGE < all.size()) inv.setItemStack(50, ItemStack.of(Material.SPECTRAL_ARROW).withCustomName(line("Next page", NamedTextColor.YELLOW)));
            return inv;
        }

        @Override
        protected void onClick(Player p, int slot) {
            if (slot == 45) { ChestMenu.forget(p); p.closeInventory(); return; }
            if (slot == 48 && page > 0) { new Menu(page - 1).open(p); return; }
            if (slot == 50) { new Menu(page + 1).open(p); return; }
            if (slot < 0 || slot >= PAGE) return;
            List<Recipe> all = sorted(p);
            int idx = page * PAGE + slot;
            if (idx >= all.size()) return;
            Recipe r = all.get(idx);
            if (!canCraft(p, r)) return;
            for (Ing i : r.ings) take(p, i);
            p.getInventory().addItemStack(ItemStack.of(r.result, r.amount));
            refresh(p);
        }
    }
}
