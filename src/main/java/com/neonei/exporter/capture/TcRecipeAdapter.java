package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import com.google.gson.JsonObject;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.item.ItemStack;
import thaumcraft.api.aspects.AspectList;
import thaumcraft.api.research.ResearchItem;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** Thaumcraft enrichment over the same all-recipes projection used by generic NEI. */
final class TcRecipeAdapter extends NeiRecipeEnrichment {
    static final TcRecipeAdapter INSTANCE = new TcRecipeAdapter();
    private static final String INFERNAL = "infernal_blastfurnace";
    private static final String SEED = "infused_seed";
    private static final String SALIS = "dev.rndmorris.salisarcana.common.compat.nei.";
    private static final String TINKERER = "thaumic.tinkerer.client.nei.";
    private static final String WITCHING = "witchinggadgets.client.nei.";

    @Override public String name() { return "tc4"; }
    @Override String machine(String className) { return type(className); }

    @Override void project(String type, ICraftingHandler nei, int index, RecipeRow row) {
        List<PositionedStack> ingredients = realIngredients(nei.getIngredientStacks(index),
                TcRecipeAdapter::isRealIngredient);
        GenericNeiAdapter.project(nei, index, row, ingredients, TcRecipeAdapter::isRealIngredient,
                otherStacksAreOutputs(type));
        row.properties.addProperty("type", type);
        if (type.startsWith("arcane_") || type.equals("wand")) {
            Integer[] slots = gridSlots(ingredients);
            if (slots != null) row.grid(!type.equals("arcane_shapeless"), slots);
        }
    }

    static String type(String className) {
        switch (className) {
            case SALIS + "WandCoreSubstitutionHandler", SALIS + "WandCapSubstitutionHandler":
                return "arcane_shapeless";
            case TINKERER + "NEINecromancyHandler": return "infusion";
            case TINKERER + "NEIInfusedSeedRecipeHandler": return SEED;
            case WITCHING + "NEIInfernalBlastfurnaceHandler": return INFERNAL;
            default: break;
        }
        if (!(className.startsWith("com.gtnewhorizons.aspectrecipeindex.nei.")
                || className.startsWith("thaumcraft.nei.")
                || className.startsWith("com.djgiannuzz.thaumcraftneiplugin."))) return null;
        String name = className.substring(className.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (name.contains("shapeless") && name.contains("arcane")) return "arcane_shapeless";
        if (name.contains("arcane")) return "arcane_shaped";
        if (name.contains("wand")) return "wand";
        if (name.contains("alchemy") || name.contains("crucible")) return "crucible";
        if (name.contains("infusion")) return "infusion";
        return null;
    }

    static boolean available(String className) {
        if (className.startsWith(SALIS)) return Loader.isModLoaded("salisarcana");
        if (className.startsWith(TINKERER)) return Loader.isModLoaded("ThaumicTinkerer");
        if (className.startsWith(WITCHING)) return Loader.isModLoaded("WitchingGadgets");
        return true;
    }

    @Override boolean otherStacksAreOutputs(String type) { return SEED.equals(type) || INFERNAL.equals(type); }

    @Override Collection<?> sourceRecipes(String type, ICraftingHandler handler) throws ReflectiveOperationException {
        if (INFERNAL.equals(type)) try {
            Object recipes = staticField(handler, "witchinggadgets.common.util.recipe.InfernalBlastfurnaceRecipe",
                    "recipes");
            if (recipes instanceof List<?> list) return list;
        } catch (ClassNotFoundException | NoSuchFieldException ignored) { /* Optional source registry. */ }
        return List.of();
    }

    @Override void enrich(String type, Object cached, Object source, RecipeRow row) throws ReflectiveOperationException {
        switch (type) {
            case SEED -> seedChances(cached, row);
            case INFERNAL -> infernal(source, row);
            default -> enrich(cached, row);
        }
    }

    private static void seedChances(Object cached, RecipeRow row) throws ReflectiveOperationException {
        if (!(field(field(cached, "wrapper"), "drops") instanceof List<?> drops)) return;
        var outputs = row.json().getAsJsonArray("outputs");
        var bySlot = new HashMap<Integer, JsonObject>();
        for (var entry : outputs) {
            JsonObject output = entry.getAsJsonObject();
            bySlot.put(output.get("slot").getAsInt(), output);
        }
        var matched = new HashSet<Integer>();
        for (int slot = 0; slot < drops.size(); slot++) {
            Object drop = drops.get(slot);
            if (!(field(drop, "stack") instanceof ItemStack stack)
                    || !(field(drop, "chance") instanceof Number number)) continue;
            float chance = number.floatValue();
            if (!Float.isFinite(chance) || chance < 0) continue;
            String key = StackSerializer.itemIdentity(stack).key();
            JsonObject output = bySlot.get(slot);
            if (output == null || matched.contains(slot) || !key.equals(output.get("key").getAsString())) {
                output = null;
                for (var entry : outputs) {
                    JsonObject candidate = entry.getAsJsonObject();
                    if (key.equals(candidate.get("key").getAsString())
                            && !matched.contains(candidate.get("slot").getAsInt())) {
                        output = candidate;
                        break;
                    }
                }
            }
            if (output == null) continue;
            matched.add(output.get("slot").getAsInt());
            float fraction = chance > 1f ? chance / 100f : chance;
            output.addProperty("chance", Math.max(1, RecipeRow.chance(Math.round(fraction * 10000f))));
        }
    }

    private static void infernal(Object source, RecipeRow row) throws ReflectiveOperationException {
        for (var entry : row.json().getAsJsonArray("outputs")) {
            JsonObject output = entry.getAsJsonObject();
            if (output.get("slot").getAsInt() > 0) output.addProperty("role", "bonus");
        }
        if (call(source, "getSmeltingTime") instanceof Number time && time.longValue() > 0)
            row.duration(time.longValue());
        if (Boolean.TRUE.equals(call(source, "isSpecial"))) row.properties.addProperty("special", true);
    }

    static void enrich(Object cached, RecipeRow row) throws ReflectiveOperationException {
        Object aspects = field(cached, "aspects");
        if (aspects instanceof AspectList list) {
            JsonObject values = new JsonObject();
            ThaumcraftDomainCollector.aspectMap(list).forEach(values::addProperty);
            row.properties.add("aspects", values);
        }
        Object instability = field(cached, "instability");
        if (instability instanceof Number n) row.properties.addProperty("instability", n);
        Object prerequisites = field(cached, "prereqs");
        if (prerequisites instanceof Iterable<?> list) for (Object prerequisite : list) {
            Object research = field(prerequisite, "researchItem");
            if (research instanceof ResearchItem item && item.key != null && !item.key.isEmpty()) {
                row.properties.addProperty("research", item.key);
                break;
            }
        }
        Object research = field(cached, "research");
        if (!row.properties.has("research") && research instanceof String key && !key.isEmpty())
            row.properties.addProperty("research", key);
    }

    private static boolean isRealIngredient(ItemStack stack) {
        return stack.getItem() != null && !isVirtualAspect(GameData.getItemRegistry().getNameForObject(stack.getItem()));
    }

    static boolean isVirtualAspect(String registry) {
        return "aspectrecipeindex:aspect".equals(registry);
    }

    static List<PositionedStack> realIngredients(List<PositionedStack> ingredients, Predicate<ItemStack> include) {
        if (ingredients == null) return List.of();
        return ingredients.stream().filter(p -> p != null && (p.items == null || p.items.length == 0
                ? p.item != null && include.test(p.item)
                : Arrays.stream(p.items).anyMatch(stack -> stack != null && include.test(stack)))).toList();
    }

    static Integer[] gridSlots(List<PositionedStack> ingredients) {
        // AspectRecipeIndex's arcane workbench and its compact NEI layout.
        Integer[] slots = RecipeGrid.slots(ingredients, 47, 38, 28, 27);
        return slots != null ? slots : RecipeGrid.slots(ingredients, 25, 6, 18, 18);
    }
}
