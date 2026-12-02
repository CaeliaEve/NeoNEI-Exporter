package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.TemplateRecipeHandler;
import com.google.gson.JsonObject;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.item.ItemStack;
import thaumcraft.api.aspects.AspectList;
import thaumcraft.api.research.ResearchItem;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

import static com.neonei.exporter.capture.NeiRecipeEnrichment.field;

/** Thaumcraft enrichment over the same all-recipes projection used by generic NEI. */
final class TcRecipeAdapter implements RecipeAdapter {
    static final TcRecipeAdapter INSTANCE = new TcRecipeAdapter();
    @Override public String name() { return "tc4"; }
    @Override public boolean supports(ICraftingHandler handler) { return type(handler.getClass().getName()) != null; }
    @Override public String categoryId(ICraftingHandler handler) { return new GenericNeiAdapter().categoryId(handler); }

    @Override public void collect(ICraftingHandler handler, RecipeEmitContext emit) throws Exception {
        var loaded = emit.prepare(rows -> GenericNeiAdapter.load(handler, emit.category(), rows));
        if (loaded == null) return;
        String type = type(handler.getClass().getName());
        emit.emit(loaded.count(), (index, row, rows) -> {
            List<PositionedStack> ingredients = realIngredients(loaded.handler().getIngredientStacks(index),
                    TcRecipeAdapter::isRealIngredient);
            GenericNeiAdapter.project(loaded.handler(), index, row, ingredients, TcRecipeAdapter::isRealIngredient, false);
            row.properties.addProperty("type", type);
            // An unfamiliar cache layout must never discard an otherwise valid generic recipe.
            rows.attempt("recipes", emit.category(), index, "tc4_enrichment", () -> {
                Object cached = ((TemplateRecipeHandler) loaded.handler()).arecipes.get(index);
                enrich(cached, row);
                return null;
            }, null);
            if (type.startsWith("arcane_") || type.equals("wand")) {
                Integer[] slots = gridSlots(ingredients);
                if (slots != null) row.grid(!type.equals("arcane_shapeless"), slots);
            }
        });
    }

    static String type(String className) {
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
