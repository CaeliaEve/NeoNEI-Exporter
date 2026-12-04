package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.TemplateRecipeHandler;
import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

final class WitcheryRecipeAdapter extends NeiRecipeEnrichment {
    static final WitcheryRecipeAdapter INSTANCE = new WitcheryRecipeAdapter();
    private static final String MOD = "com.emoniph.witchery.";
    private static final String STOCK = MOD + "integration.NEI";
    private static final String EXTRAS = "alkalus.main.nei.NEI_Handler_";
    private static final int OVEN_BASE_BYPRODUCT_CHANCE = 3000;

    record Ritual(Object registry, Object action, Object recipe) {}

    @Override public String name() { return "witchery"; }

    @Override String machine(String className) {
        return switch (className) {
            case STOCK + "WitchesOvenRecipeHandler", EXTRAS + "Oven" -> "oven";
            case STOCK + "DistilleryRecipeHandler", EXTRAS + "Distillery" -> "distillery";
            case STOCK + "SpinningWheelRecipeHandler", EXTRAS + "SpinningWheel" -> "spinning_wheel";
            case STOCK + "KettleRecipeHandler", EXTRAS + "Kettle" -> "kettle";
            case STOCK + "CauldronRecipeHandler", EXTRAS + "Cauldron" -> "cauldron";
            default -> null;
        };
    }

    @Override Collection<?> sourceRecipes(String machine, ICraftingHandler handler) throws ReflectiveOperationException {
        if ("kettle".equals(machine)) {
            return (Collection<?>) field(staticCall(handler, MOD + "crafting.KettleRecipes", "instance"), "recipes");
        }
        if ("cauldron".equals(machine)) {
            Object registry = staticField(handler, MOD + "brewing.WitcheryBrewRegistry", "INSTANCE");
            List<Ritual> result = new ArrayList<>();
            // The NEI cache is built from this same nested iteration, in order.
            for (Object action : (List<?>) call(registry, "getRecipes"))
                for (Object expanded : (List<?>) call(action, "getExpandedRecipes"))
                    result.add(new Ritual(registry, action, expanded));
            return result;
        }
        return List.of();
    }

    @Override void project(String machine, ICraftingHandler nei, int index, RecipeRow row) throws Exception {
        row.properties.addProperty("type", machine);
        Object cached = ((TemplateRecipeHandler) nei).arecipes.get(index);
        switch (machine) {
            case "oven" -> projectOven(cached, nei.getResultStack(index), row);
            case "distillery" -> projectDistillery(nei, index, cached, row);
            default -> {
                var ingredients = usageInputs(nei.getIngredientStacks(index),
                        new PositionedStack[]{nei.getResultStack(index)});
                GenericNeiAdapter.project(nei, index, row, ingredients, s -> true, false);
            }
        }
    }

    static void projectDistillery(ICraftingHandler nei, int index, Object cached, RecipeRow row)
            throws ReflectiveOperationException {
        var result = nei.getResultStack(index);
        var outputs = (PositionedStack[]) field(cached, "outputs");
        var ingredients = usageInputs(nei.getIngredientStacks(index), outputs);
        if (result == null && outputs != null) {
            // WitcheryExtras also displays the outputs via getOtherStacks, which omits empty slots.
            for (int slot = 0; slot < ingredients.size(); slot++) {
                var ingredient = ingredients.get(slot);
                if (ingredient != null) itemInput(row, slot, ingredient, ingredient.getChance());
            }
        } else {
            GenericNeiAdapter.project(nei, index, row, ingredients, s -> true, false);
        }
        if (outputs != null)
            for (int slot = result == null ? 0 : 1; slot < outputs.length; slot++)
                itemOutput(row, slot, outputs[slot], 10000, "result");
    }

    private static List<PositionedStack> usageInputs(List<PositionedStack> displayed, PositionedStack[] outputs) {
        // Witchery includes its outputs in getIngredients so they participate in NEI's usage search.
        // Compare the slots themselves; a real ingredient can have the same item as an output.
        List<PositionedStack> inputs = new ArrayList<>(displayed);
        if (outputs != null) for (var result : outputs) inputs.removeIf(slot -> slot == result);
        return inputs;
    }

    static void projectOven(Object cached, PositionedStack result, RecipeRow row) throws Exception {
        var byproduct = (PositionedStack) field(cached, "byproduct");
        var jar = (PositionedStack) field(cached, "jar");
        itemInput(row, 0, (PositionedStack) field(cached, "ingred"), 10000);
        itemOutput(row, 0, result, 10000, "result");
        if (byproduct != null) {
            // The tile consumes one jar only when it produces a fume. Funnels can raise this base chance.
            itemInput(row, 1, jar, OVEN_BASE_BYPRODUCT_CHANCE);
            itemOutput(row, 1, byproduct, OVEN_BASE_BYPRODUCT_CHANCE, "byproduct");
        }
    }

    private static void itemInput(RecipeRow row, int slot, PositionedStack input, int chance) {
        if (input == null) return;
        JsonArray choices = new JsonArray();
        ItemStack[] variants = input.items;
        if (variants == null || variants.length == 0) variants = new ItemStack[]{input.item};
        for (ItemStack stack : variants)
            if (stack != null) choices.add(GenericNeiAdapter.itemChoice(stack.copy(), chance, false));
        row.input(slot, "item", choices);
    }

    private static void itemOutput(RecipeRow row, int slot, PositionedStack output, int chance, String role) {
        if (output == null || output.item == null) return;
        ItemStack safe = output.item.copy();
        row.output(slot, "item", StackSerializer.item(safe).key(), safe.stackSize, chance, role);
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row) throws Exception {
        switch (machine) {
            case "oven" -> {
                jar(row, field(cached, "jar"));
                String byproduct = key(field(cached, "byproduct"));
                if (byproduct != null) {
                    row.properties.addProperty("byproduct", byproduct);
                    row.properties.addProperty("baseByproductChance", OVEN_BASE_BYPRODUCT_CHANCE);
                }
            }
            case "distillery" -> {
                jar(row, field(cached, "jars"));
                JsonArray secondary = new JsonArray();
                if (field(cached, "outputs") instanceof PositionedStack[] outputs)
                    for (int i = 1; i < outputs.length; i++) {
                        String key = key(outputs[i]);
                        if (key != null) secondary.add(new JsonPrimitive(key));
                    }
                row.properties.add("secondaryOutputs", secondary);
            }
            case "kettle" -> {
                number(row, "altarPower", call(source, "getRequiredPower"));
                number(row, "familiar", field(source, "familiarType"));
                if (call(source, "getColor") instanceof Number rgb)
                    row.properties.addProperty("color", DomainRows.color(rgb.intValue()));
                number(row, "dimension", field(source, "dimension"));
                number(row, "hatBonus", field(source, "hatBonus"));
            }
            case "cauldron" -> {
                if (source instanceof Ritual ritual) {
                    String id = key(call(field(ritual.action, "ITEM_KEY"), "toStack"));
                    if (id != null) row.properties.addProperty("ritual", id);
                }
                if (call(cached, "getPower") instanceof Number cachedPower) {
                    row.properties.addProperty("altarPower", cachedPower);
                } else if (source instanceof Ritual ritual
                        && field(ritual.recipe, "ingredients") instanceof ItemStack[] ingredients) {
                    var power = ritual.registry.getClass().getMethod("getAltarPower", ItemStack.class);
                    int total = 0;
                    for (ItemStack stack : ingredients) if (stack != null)
                        total += Math.max(0, (Integer) power.invoke(ritual.registry, stack.copy()));
                    row.properties.addProperty("altarPower", total);
                }
            }
            default -> { /* Spinning wheel ingredients and result are already complete. */ }
        }
    }

    private static void jar(RecipeRow row, Object jar) {
        String key = key(jar);
        if (key == null) return;
        row.properties.addProperty("jar", key);
        row.properties.addProperty("jars", ((PositionedStack) jar).item.stackSize);
    }

    private static String key(Object value) {
        if (value instanceof PositionedStack positioned) value = positioned.item;
        return value instanceof ItemStack stack ? StackSerializer.item(stack.copy()).key() : null;
    }
}
