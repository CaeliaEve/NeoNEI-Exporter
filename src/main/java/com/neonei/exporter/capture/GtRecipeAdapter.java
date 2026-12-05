package com.neonei.exporter.capture;

import codechicken.nei.recipe.ICraftingHandler;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import gregtech.api.recipe.RecipeCategory;
import gregtech.api.recipe.RecipeMap;
import gregtech.api.recipe.RecipeMetadataKey;
import gregtech.api.util.GTRecipe;
import gregtech.api.util.GTUtility;
import gregtech.nei.GTNEIDefaultHandler;
import gregtech.nei.GTNEIImprintHandler;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

final class GtRecipeAdapter implements RecipeAdapter {
    static final GtRecipeAdapter INSTANCE = new GtRecipeAdapter();

    @Override public String name() { return "gt5u"; }
    @Override public boolean supports(ICraftingHandler handler) {
        return handler instanceof GTNEIDefaultHandler || handler instanceof GTNEIImprintHandler;
    }

    @Override
    public String categoryId(ICraftingHandler handler) {
        if (handler instanceof GTNEIImprintHandler) return new GenericNeiAdapter().categoryId(handler);
        String id = handler.getOverlayIdentifier();
        return id == null || id.isEmpty() ? ((GTNEIDefaultHandler) handler).getRecipeMap().unlocalizedName : id;
    }

    @Override
    public void collect(ICraftingHandler handler, RecipeEmitContext emit) throws Exception {
        if (handler instanceof GTNEIImprintHandler) {
            var loaded = emit.prepare(rows -> GenericNeiAdapter.load(handler, emit.category(), rows));
            if (loaded != null) emit.emit(loaded.count(), (index, row) -> projectImprint(loaded.handler(), index, row));
            return;
        }
        NativeRecipes nativeRecipes = emit.prepare(rows -> {
            RecipeMap<?> map = ((GTNEIDefaultHandler) handler).getRecipeMap();
            RecipeCategory category = RecipeCategory.ALL_RECIPE_CATEGORIES.get(emit.category());
            // GT registers subcategory handlers even when the UI merges them into the main tab.
            // Keep native recipe ownership so each registered category contributes its rows once.
            Collection<GTRecipe> recipes = category == null || category.recipeMap != map ? map.getAllRecipes()
                    : map.getBackend().getRecipesByCategory(category);
            return new NativeRecipes(new ArrayList<>(recipes), map.getAmperage(), rows.attempt("recipes", emit.category(), -1,
                    "gt_metadata_key", GtRecipeAdapter::metadataIdentifier, null));
        });
        if (nativeRecipes != null) emit.emit(nativeRecipes.list(),
                (recipe, row) -> project(recipe, nativeRecipes, row));
    }

    static void projectImprint(ICraftingHandler handler, int index, RecipeRow row) {
        GenericNeiAdapter.project(handler, index, row);
        row.properties.addProperty("type", "circuit_imprinting");
    }

    private record NativeRecipes(List<GTRecipe> list, int amperage, Field identifier) {}

    private static void project(GTRecipe recipe, NativeRecipes source, RecipeRow row) throws IllegalAccessException {
        row.power(recipe.mDuration, recipe.mEUt);
        if (recipe.getMetadataStorage() != null && source.identifier() != null) {
            for (var entry : recipe.getMetadataStorage().getEntries()) {
                String key = (String) source.identifier().get(entry.getKey());
                Object value = entry.getValue();
                if (value instanceof String text) row.properties.addProperty(key, text);
                else if (value instanceof Boolean flag) row.properties.addProperty(key, flag);
                else if (value instanceof Number number && safeNumber(number)) {
                    row.properties.addProperty(key, number);
                }
            }
        }
        row.properties.addProperty("specialValue", recipe.mSpecialValue);
        row.properties.addProperty("amperage", source.amperage());
        row.properties.addProperty("enabled", recipe.mEnabled);
        row.properties.addProperty("fake", recipe.mFakeRecipe);
        if (recipe.getNeiDesc() != null) for (String note : recipe.getNeiDesc()) {
            if (note != null) row.notes.add(new JsonPrimitive(note));
        }

        int itemInputs = recipe.mInputs == null ? 0 : recipe.mInputs.length;
        for (int slot = 0; slot < itemInputs; slot++) {
            ItemStack stack = recipe.mInputs[slot];
            if (stack == null) continue;
            JsonArray choices = new JsonArray();
            choices.add(itemChoice(stack, recipe.getInputChance(slot), recipe.isNBTSensitive, row));
            row.input(slot, "item", choices);
        }
        JsonArray special = new JsonArray();
        addSpecial(recipe.mSpecialItems, special, recipe.isNBTSensitive, row);
        row.input(itemInputs, "item", special);

        int fluidInputs = recipe.mFluidInputs == null ? 0 : recipe.mFluidInputs.length;
        int altInputs = recipe.mAltFluidInputs == null ? 0 : recipe.mAltFluidInputs.length;
        for (int slot = 0; slot < Math.max(fluidInputs, altInputs); slot++) {
            JsonArray choices = new JsonArray();
            FluidStack[] alternatives = slot < altInputs ? recipe.mAltFluidInputs[slot] : null;
            if (alternatives != null) {
                for (FluidStack fluid : alternatives) if (fluid != null) {
                    choices.add(fluidChoice(fluid, recipe.getFluidInputChance(slot)));
                }
            } else if (slot < fluidInputs && recipe.mFluidInputs[slot] != null) {
                choices.add(fluidChoice(recipe.mFluidInputs[slot], recipe.getFluidInputChance(slot)));
            }
            row.input(slot, "fluid", choices);
        }
        if (recipe.mOutputs != null) for (int slot = 0; slot < recipe.mOutputs.length; slot++) {
            ItemStack stack = recipe.mOutputs[slot];
            if (stack != null) {
                ItemStack safe = stack.copy();
                row.output(slot, "item", StackSerializer.item(safe).key(), safe.stackSize,
                        recipe.getOutputChance(slot), "result");
            }
        }
        if (recipe.mFluidOutputs != null) for (int slot = 0; slot < recipe.mFluidOutputs.length; slot++) {
            FluidStack stack = recipe.mFluidOutputs[slot];
            if (stack != null) row.output(slot, "fluid", StackSerializer.fluid(stack).key(), stack.amount,
                    recipe.getFluidOutputChance(slot), "result");
        }
    }

    private static void addSpecial(Object value, JsonArray choices, boolean sensitive, RecipeRow row) {
        if (value instanceof ItemStack stack) choices.add(itemChoice(stack, 0, sensitive, row));
        else {
            Iterable<?> stacks = value instanceof Object[] array ? Arrays.asList(array)
                    : value instanceof Iterable<?> iterable ? iterable : null;
            if (stacks != null) for (Object entry : stacks) {
                if (entry instanceof ItemStack stack) choices.add(itemChoice(stack, 0, sensitive, row));
            }
        }
    }

    private static JsonObject itemChoice(ItemStack stack, int chance, boolean sensitive, RecipeRow row) {
        stack = stack.copy();
        var ref = StackSerializer.item(stack);
        if (GTUtility.isAnyIntegratedCircuit(stack)) {
            row.properties.addProperty("circuit", ref.meta() & 255);
        }
        String match = ref.meta() == OreDictionary.WILDCARD_VALUE ? "wildcard_meta" : sensitive ? "exact" : "ignore_nbt";
        return RecipeRow.choice(ref.key(), stack.stackSize, chance, match);
    }

    private static JsonObject fluidChoice(FluidStack stack, int chance) {
        return RecipeRow.choice(StackSerializer.fluid(stack).key(), stack.amount, chance, "fluid");
    }

    private static boolean safeNumber(Number number) {
        if (number instanceof Float || number instanceof Double) return Double.isFinite(number.doubleValue());
        return number instanceof Byte || number instanceof Short || number instanceof Integer || number instanceof Long
                || number.getClass() == BigDecimal.class || number.getClass() == BigInteger.class;
    }

    private static Field metadataIdentifier() throws ReflectiveOperationException {
        Field field = RecipeMetadataKey.class.getDeclaredField("identifier");
        field.setAccessible(true);
        return field;
    }
}
