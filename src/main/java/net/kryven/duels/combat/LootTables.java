package net.kryven.duels.combat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Point;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.EnchantmentList;
import net.minestom.server.registry.RegistryKey;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Block-Drops 1:1 aus den ECHTEN Vanilla-Loot-Tabellen (die Datei {@code block_loot_tables.json} kommt mit dem
 * Minestom-Datenpaket, identisch zum Datapack des Servers). Unterstuetzt alles, was dort vorkommt: Pools mit Rolls,
 * Eintraege item/alternatives, Funktionen set_count (konstant/uniform/binomial), apply_bonus (Fortune: ore_drops,
 * uniform_bonus_count, binomial_with_bonus_count), limit_count, explosion_decay, Bedingungen match_tool (Item und
 * Verzauberung, z. B. Silk Touch/Schere), block_state_property, table_bonus, random_chance, survives_explosion, any_of,
 * inverted, location_check. Nicht unterstuetzt (ohne Auswirkung hier): Komponenten-Kopien von Block-Entities (Namen, Inhalte).
 */
public final class LootTables {

    private static final JsonObject TABLES = load("block_loot_tables.json");
    private static final JsonObject ENTITY_TABLES = load("entity_loot_tables.json");

    private LootTables() {}

    private static JsonObject load(String file) {
        try (InputStream in = LootTables.class.getClassLoader().getResourceAsStream("net/minestom/data/loot_tables/" + file)) {
            if (in == null) return new JsonObject();
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception e) {
            System.err.println("[LootTables] Konnte Loot-Tabelle nicht laden: " + e);
            return new JsonObject();
        }
    }

    /** Kontext eines Drops. {@code explosionRadius} &gt; 0: Sprengung (survives_explosion/explosion_decay greifen). */
    public record Ctx(Instance instance, Point pos, Block block, ItemStack tool, float explosionRadius,
                      boolean killedByPlayer, int looting, boolean onFire, boolean smelts, int slimeSize) {
        /** Block-Kontext (Abbau/Sprengung). */
        public static Ctx block(Instance instance, Point pos, Block block, ItemStack tool, float explosionRadius) {
            return new Ctx(instance, pos, block, tool, explosionRadius, false, 0, false, false, 0);
        }

        /** Entity-Kontext (Tod eines Mobs): Spielerkill, Looting-Stufe, brennend, Waffe mit Fire Aspect, Slime-Groesse. */
        public static Ctx entity(boolean killedByPlayer, int looting, boolean onFire, boolean smelts, int slimeSize) {
            return new Ctx(null, null, Block.AIR, ItemStack.AIR, 0f, killedByPlayer, looting, onFire, smelts, slimeSize);
        }
    }

    /** Drops fuer den abgebauten/gesprengten Block (leer, wenn es keine Tabelle gibt). */
    public static List<ItemStack> blockDrops(Ctx ctx) {
        JsonObject table = TABLES.has(ctx.block.name()) ? TABLES.getAsJsonObject(ctx.block.name()) : null;
        return roll(table, ctx);
    }

    /** Drops eines getoeteten Mobs ({@code key} z. B. "minecraft:zombie", Schafe "minecraft:sheep/white"). */
    public static List<ItemStack> entityDrops(String key, Ctx ctx) {
        JsonObject table = ENTITY_TABLES.has(key) ? ENTITY_TABLES.getAsJsonObject(key) : null;
        return roll(table, ctx);
    }

    private static List<ItemStack> roll(JsonObject table, Ctx ctx) {
        List<ItemStack> out = new ArrayList<>();
        if (table == null || !table.has("pools")) return out;
        for (JsonElement pe : table.getAsJsonArray("pools")) {
            JsonObject pool = pe.getAsJsonObject();
            if (!conditions(pool, ctx)) continue;
            int rolls = (int) Math.floor(number(pool.get("rolls"), 1.0));
            for (int r = 0; r < rolls; r++) {
                List<JsonObject> candidates = new ArrayList<>();
                int totalWeight = 0;
                for (JsonElement ee : pool.getAsJsonArray("entries")) {
                    JsonObject e = ee.getAsJsonObject();
                    if (!conditions(e, ctx)) continue;
                    candidates.add(e);
                    totalWeight += e.has("weight") ? e.get("weight").getAsInt() : 1;
                }
                if (candidates.isEmpty()) continue;
                JsonObject chosen = candidates.get(0);
                if (candidates.size() > 1) {
                    int pick = ThreadLocalRandom.current().nextInt(Math.max(1, totalWeight));
                    for (JsonObject c : candidates) {
                        pick -= c.has("weight") ? c.get("weight").getAsInt() : 1;
                        if (pick < 0) { chosen = c; break; }
                    }
                }
                ItemStack st = resolve(chosen, ctx);
                if (st != null && !st.isAir()) out.add(applyFunctions(table, st, ctx)); // Tabellen-weite Funktionen
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ Eintraege

    private static ItemStack resolve(JsonObject entry, Ctx ctx) {
        String type = entry.has("type") ? entry.get("type").getAsString() : "minecraft:item";
        switch (type) {
            case "minecraft:item" -> {
                Material m = Material.fromKey(entry.get("name").getAsString());
                if (m == null) return null;
                ItemStack st = ItemStack.of(m);
                st = applyFunctions(entry, st, ctx);
                return st;
            }
            case "minecraft:alternatives" -> {
                for (JsonElement ce : entry.getAsJsonArray("children")) {
                    JsonObject child = ce.getAsJsonObject();
                    if (!conditions(child, ctx)) continue;
                    ItemStack st = resolve(child, ctx);
                    if (st != null && !st.isAir()) return st;
                }
                return null;
            }
            default -> {
                return null; // dynamic (Tontopf-Scherben) u. a.
            }
        }
    }

    // ------------------------------------------------------------------ Funktionen

    private static ItemStack applyFunctions(JsonObject holder, ItemStack st, Ctx ctx) {
        if (!holder.has("functions")) return st;
        var rnd = ThreadLocalRandom.current();
        for (JsonElement fe : holder.getAsJsonArray("functions")) {
            JsonObject f = fe.getAsJsonObject();
            if (f.has("conditions") && !conditions(f, ctx)) continue;
            String fn = f.get("function").getAsString();
            switch (fn) {
                case "minecraft:set_count" -> {
                    int n = (int) Math.round(number(f.get("count"), 1.0));
                    boolean add = f.has("add") && f.get("add").getAsBoolean();
                    st = st.withAmount(Math.max(0, add ? st.amount() + n : n));
                }
                case "minecraft:limit_count" -> {
                    JsonObject lim = f.getAsJsonObject("limit");
                    int amount = st.amount();
                    if (lim.has("min")) amount = Math.max(amount, (int) number(lim.get("min"), 0));
                    if (lim.has("max")) amount = Math.min(amount, (int) number(lim.get("max"), 64));
                    st = st.withAmount(amount);
                }
                case "minecraft:apply_bonus" -> {
                    int lvl = enchantLevel(ctx.tool, f.get("enchantment").getAsString());
                    if (lvl <= 0) break;
                    String formula = f.get("formula").getAsString();
                    int count = st.amount();
                    if (formula.equals("minecraft:ore_drops")) {
                        int mul = Math.max(0, rnd.nextInt(lvl + 2) - 1) + 1;
                        count *= mul;
                    } else if (formula.equals("minecraft:uniform_bonus_count")) {
                        int mult = f.getAsJsonObject("parameters").get("bonusMultiplier").getAsInt();
                        count += rnd.nextInt(mult * lvl + 1);
                    } else if (formula.equals("minecraft:binomial_with_bonus_count")) {
                        JsonObject par = f.getAsJsonObject("parameters");
                        int trials = par.get("extra").getAsInt() + lvl;
                        double p = par.get("probability").getAsDouble();
                        for (int i = 0; i < trials; i++) if (rnd.nextDouble() < p) count++;
                    }
                    st = st.withAmount(count);
                }
                case "minecraft:enchanted_count_increase" -> {
                    if (ctx.looting > 0) {
                        double add = number(f.get("count"), 0) * ctx.looting;
                        st = st.withAmount(st.amount() + (int) add);
                    }
                }
                case "minecraft:furnace_smelt" -> {
                    String name = st.material().name();
                    Material cooked = Material.fromKey(name.replace("minecraft:", "minecraft:cooked_"));
                    if (cooked != null) st = ItemStack.of(cooked, st.amount());
                }
                case "minecraft:explosion_decay" -> {
                    if (ctx.explosionRadius > 0) {
                        int kept = 0;
                        for (int i = 0; i < st.amount(); i++) if (rnd.nextFloat() <= 1.0f / ctx.explosionRadius) kept++;
                        st = st.withAmount(kept);
                    }
                }
                default -> { /* copy_components, copy_state: keine Wirkung auf die Drop-Menge */ }
            }
        }
        return st;
    }

    // ------------------------------------------------------------------ Bedingungen

    private static boolean conditions(JsonObject holder, Ctx ctx) {
        if (!holder.has("conditions")) return true;
        for (JsonElement ce : holder.getAsJsonArray("conditions")) if (!condition(ce.getAsJsonObject(), ctx)) return false;
        return true;
    }

    private static boolean condition(JsonObject c, Ctx ctx) {
        String type = c.get("condition").getAsString();
        var rnd = ThreadLocalRandom.current();
        switch (type) {
            case "minecraft:killed_by_player" -> {
                return ctx.killedByPlayer;
            }
            case "minecraft:random_chance_with_enchanted_bonus" -> {
                double chance;
                if (ctx.looting > 0) {
                    JsonObject lin = c.getAsJsonObject("enchanted_chance");
                    chance = lin.get("base").getAsDouble() + (ctx.looting - 1) * lin.get("per_level_above_first").getAsDouble();
                } else chance = c.get("unenchanted_chance").getAsDouble();
                return rnd.nextDouble() < chance;
            }
            case "minecraft:entity_properties" -> {
                JsonObject pred = c.has("predicate") ? c.getAsJsonObject("predicate") : new JsonObject();
                if (pred.entrySet().isEmpty()) return true;
                String who = c.has("entity") ? c.get("entity").getAsString() : "this";
                if (who.equals("this") && pred.has("flags") && pred.getAsJsonObject("flags").has("is_on_fire")) {
                    return pred.getAsJsonObject("flags").get("is_on_fire").getAsBoolean() == ctx.onFire;
                }
                if (who.equals("direct_attacker") && pred.has("equipment")) return ctx.smelts;
                if (who.equals("this") && pred.has("type_specific") && pred.getAsJsonObject("type_specific").has("size")) {
                    var sz = pred.getAsJsonObject("type_specific").get("size");
                    if (sz.isJsonPrimitive()) return ctx.slimeSize == sz.getAsInt();
                    var o = sz.getAsJsonObject();
                    return (!o.has("min") || ctx.slimeSize >= o.get("min").getAsInt()) && (!o.has("max") || ctx.slimeSize <= o.get("max").getAsInt());
                }
                return false; // Reiter, Kinder, Skelett-Angreifer ... kommen bei unseren Mobs nicht vor
            }
            case "minecraft:damage_source_properties" -> {
                return false;
            }
            case "minecraft:survives_explosion" -> {
                return ctx.explosionRadius <= 0 || rnd.nextFloat() <= 1.0f / ctx.explosionRadius;
            }
            case "minecraft:random_chance" -> {
                return rnd.nextDouble() < number(c.get("chance"), 1.0);
            }
            case "minecraft:table_bonus" -> {
                int lvl = enchantLevel(ctx.tool, c.get("enchantment").getAsString());
                JsonArray ch = c.getAsJsonArray("chances");
                double chance = ch.get(Math.min(lvl, ch.size() - 1)).getAsDouble();
                return rnd.nextDouble() < chance;
            }
            case "minecraft:match_tool" -> {
                return matchTool(c.getAsJsonObject("predicate"), ctx.tool);
            }
            case "minecraft:block_state_property" -> {
                if (c.has("block") && !ctx.block.name().equals(c.get("block").getAsString())) return false;
                if (!c.has("properties")) return true;
                for (Map.Entry<String, JsonElement> p : c.getAsJsonObject("properties").entrySet()) {
                    String have = ctx.block.getProperty(p.getKey());
                    if (p.getValue().isJsonObject()) {
                        JsonObject range = p.getValue().getAsJsonObject();
                        try {
                            int v = Integer.parseInt(have);
                            if (range.has("min") && v < range.get("min").getAsInt()) return false;
                            if (range.has("max") && v > range.get("max").getAsInt()) return false;
                        } catch (Exception e) { return false; }
                    } else if (have == null || !have.equals(p.getValue().getAsString())) return false;
                }
                return true;
            }
            case "minecraft:any_of" -> {
                for (JsonElement t : c.getAsJsonArray("terms")) if (condition(t.getAsJsonObject(), ctx)) return true;
                return false;
            }
            case "minecraft:all_of" -> {
                for (JsonElement t : c.getAsJsonArray("terms")) if (!condition(t.getAsJsonObject(), ctx)) return false;
                return true;
            }
            case "minecraft:inverted" -> {
                return !condition(c.getAsJsonObject("term"), ctx);
            }
            case "minecraft:location_check" -> {
                if (ctx.instance == null || ctx.pos == null) return true;
                int oy = c.has("offsetY") ? c.get("offsetY").getAsInt() : 0;
                JsonObject blockPred = c.getAsJsonObject("predicate").has("block") ? c.getAsJsonObject("predicate").getAsJsonObject("block") : null;
                if (blockPred == null) return true;
                Block at = ctx.instance.getBlock(ctx.pos.add(0, oy, 0));
                if (blockPred.has("blocks") && !at.name().equals(blockPred.get("blocks").getAsString())) return false;
                if (blockPred.has("state")) {
                    for (Map.Entry<String, JsonElement> p : blockPred.getAsJsonObject("state").entrySet()) {
                        String have = at.getProperty(p.getKey());
                        if (have == null || !have.equals(p.getValue().getAsString())) return false;
                    }
                }
                return true;
            }
            default -> {
                return true; // entity_properties (leer) u. a.
            }
        }
    }

    private static boolean matchTool(JsonObject pred, ItemStack tool) {
        if (pred.has("items")) {
            String items = pred.get("items").getAsString();
            if (items.startsWith("#")) return false; // Tags kommen nur fuer Cluster-Entities vor
            if (!tool.material().name().equals(items)) return false;
        }
        if (pred.has("predicates")) {
            JsonObject preds = pred.getAsJsonObject("predicates");
            if (preds.has("minecraft:enchantments")) {
                for (JsonElement ee : preds.getAsJsonArray("minecraft:enchantments")) {
                    JsonObject e = ee.getAsJsonObject();
                    int lvl = enchantLevel(tool, e.get("enchantments").getAsString());
                    int min = e.has("levels") && e.getAsJsonObject("levels").has("min") ? e.getAsJsonObject("levels").get("min").getAsInt() : 1;
                    if (lvl < min) return false;
                }
            }
        }
        return true;
    }

    private static int enchantLevel(ItemStack item, String key) {
        EnchantmentList list = item.get(DataComponents.ENCHANTMENTS);
        if (list == null) return 0;
        return list.level(RegistryKey.of(key));
    }

    /** Zahl oder Zahlen-Provider ({@code {"type":"minecraft:uniform","min":..,"max":..}}, binomial {"n","p"}). */
    private static double number(JsonElement e, double def) {
        if (e == null || e.isJsonNull()) return def;
        if (e.isJsonPrimitive()) return e.getAsDouble();
        JsonObject o = e.getAsJsonObject();
        String type = o.has("type") ? o.get("type").getAsString() : "minecraft:constant";
        var rnd = ThreadLocalRandom.current();
        switch (type) {
            case "minecraft:uniform" -> {
                double min = number(o.get("min"), 0), max = number(o.get("max"), 0);
                return Math.floor(min) + rnd.nextInt((int) (Math.floor(max) - Math.floor(min)) + 1);
            }
            case "minecraft:binomial" -> {
                int n = (int) number(o.get("n"), 0);
                double p = number(o.get("p"), 0);
                int c = 0;
                for (int i = 0; i < n; i++) if (rnd.nextDouble() < p) c++;
                return c;
            }
            default -> {
                return o.has("value") ? number(o.get("value"), def) : def;
            }
        }
    }
}
