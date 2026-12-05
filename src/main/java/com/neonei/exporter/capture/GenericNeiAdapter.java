package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.item.ItemFluidDisplay;
import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.StackInfo;
import codechicken.nei.recipe.TemplateRecipeHandler;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.oredict.OreDictionary;
import org.apache.logging.log4j.LogManager;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Predicate;

final class GenericNeiAdapter implements RecipeAdapter {
    private static final boolean HAS_AUXILIARY_STACKS = hasAuxiliaryStacks();

    record Loaded(ICraftingHandler handler, int count) {}

    @Override public String name() { return "generic_nei"; }
    @Override public boolean supports(ICraftingHandler handler) { return true; }

    @Override
    public String categoryId(ICraftingHandler handler) {
        String id = handler.getHandlerId();
        return id == null || id.isEmpty() ? handler.getClass().getName() : id;
    }

    @Override
    public void collect(ICraftingHandler handler, RecipeEmitContext emit) throws Exception {
        Loaded loaded = emit.prepare(rows -> load(handler, emit.category(), rows));
        if (loaded != null) emit.emit(loaded.count(), (index, row) -> project(loaded.handler(), index, row));
    }

    static Loaded load(ICraftingHandler handler, String category, CaptureRows rows) throws Exception {
        // NEI's own all-recipes entry point handles transfer rectangles and gives us a private cache.
        if (handler instanceof TemplateRecipeHandler template) {
            Loaded all = tryLoad(rows, category, template::getAllRecipeHandler);
            if (all != null) return all;
        }
        String overlay = rows.attempt("recipes", category, -1, "overlay_id", handler::getOverlayIdentifier, null);
        if (overlay != null && !overlay.isEmpty() && !"all".equals(overlay)) {
            Loaded matching = tryLoad(rows, category, () -> handler.getRecipeHandler(overlay));
            if (matching != null) return matching;
        }
        return tryLoad(rows, category, () -> handler.getRecipeHandler("all"));
    }

    private static Loaded tryLoad(CaptureRows rows, String category, Callable<ICraftingHandler> factory)
            throws Exception {
        return rows.attempt("recipes", category, -1, "nei_recipe_handler", () -> {
            ICraftingHandler handler = factory.call();
            int count = handler == null ? 0 : handler.numRecipes();
            return count > 0 ? new Loaded(handler, count) : null;
        }, null);
    }

    static void project(ICraftingHandler handler, int index, RecipeRow row) {
        project(handler, index, row, handler.getIngredientStacks(index), stack -> true, false);
    }

    static void project(ICraftingHandler handler, int index, RecipeRow row, List<PositionedStack> ingredients,
                        Predicate<ItemStack> include, boolean otherStacksAreOutputs) {
        int inputs = projectInputs(row, 0, ingredients, include);
        PositionedStack result = handler.getResultStack(index);
        List<PositionedStack> others = handler.getOtherStacks(index);
        List<PositionedStack> auxiliary;
        if (result != null && !otherStacksAreOutputs) {
            positionedOutput(row, 0, result);
            auxiliary = others;
        } else {
            if (result != null) positionedOutput(row, 0, result);
            int slot = result == null ? 0 : 1;
            if (others != null) for (PositionedStack output : others) positionedOutput(row, slot++, output);
            auxiliary = !otherStacksAreOutputs && HAS_AUXILIARY_STACKS ? handler.getAuxiliaryStacks(index) : null;
        }
        // NEI exposes fuel and catalysts without a consumption rule. Keep them visible without inventing costs.
        if (auxiliary != null) for (PositionedStack stack : auxiliary) {
            positionedInput(row, inputs++, stack, true, include);
        }
    }

    static int projectInputs(RecipeRow row, int slot, List<?> ingredients, Predicate<ItemStack> include) {
        if (ingredients != null) for (Object ingredient : ingredients) {
            if (ingredient instanceof PositionedStack stack) positionedInput(row, slot, stack, false, include);
            slot++;
        }
        return slot;
    }

    private static void positionedInput(RecipeRow row, int slot, PositionedStack input, boolean auxiliary,
                                        Predicate<ItemStack> include) {
        if (input == null) return;
        JsonArray items = new JsonArray();
        JsonArray fluids = new JsonArray();
        ItemStack[] variants = input.items;
        if (variants == null || variants.length == 0) variants = new ItemStack[]{input.item};
        for (ItemStack stack : variants) {
            if (stack == null) continue;
            stack = stack.copy();
            if (!include.test(stack)) continue;
            FluidStack fluid = displayFluid(stack);
            int chance = auxiliary ? 0 : input.getChance();
            if (fluid != null) fluids.add(RecipeRow.choice(StackSerializer.fluid(fluid).key(), fluid.amount,
                    chance, "fluid"));
            else items.add(safeItemChoice(stack, chance, false));
        }
        row.input(slot, "item", items);
        row.input(slot, "fluid", fluids);
    }

    static JsonObject itemChoice(ItemStack stack, int chance, boolean ignoreNbt) {
        return safeItemChoice(stack.copy(), chance, ignoreNbt);
    }

    private static JsonObject safeItemChoice(ItemStack stack, int chance, boolean ignoreNbt) {
        var ref = StackSerializer.item(stack);
        String match = ref.meta() == OreDictionary.WILDCARD_VALUE ? "wildcard_meta"
                : ignoreNbt ? "ignore_nbt" : "exact";
        return RecipeRow.choice(ref.key(), stack.stackSize, chance, match);
    }

    static void positionedOutput(RecipeRow row, int slot, PositionedStack output) {
        if (output == null) return;
        ItemStack stack = output.item;
        if (stack == null && output.items != null) {
            for (ItemStack alternative : output.items) if (alternative != null) {
                stack = alternative;
                break;
            }
        }
        if (stack == null) return;
        stack = stack.copy();
        FluidStack fluid = displayFluid(stack);
        if (fluid != null) row.output(slot, "fluid", StackSerializer.fluid(fluid).key(), fluid.amount,
                output.getChance(), "result");
        else row.output(slot, "item", StackSerializer.item(stack).key(), stack.stackSize, output.getChance(), "result");
    }

    private static FluidStack displayFluid(ItemStack stack) {
        // Native NEI tanks store the exact amount on their display stack.
        if (stack.getItem() instanceof ItemFluidDisplay display) return display.getFluid(stack);
        return StackInfoAccess.AVAILABLE && StackInfo.isFluidDisplayItem(stack) ? StackInfo.getFluid(stack) : null;
    }

    private static final class StackInfoAccess {
        private static final boolean AVAILABLE = available();

        private static boolean available() {
            try {
                // StackInfo probes optional GT classes during static initialization.
                Class.forName(StackInfo.class.getName(), true, StackInfo.class.getClassLoader());
                return true;
            } catch (ClassNotFoundException | LinkageError failure) {
                LogManager.getLogger("NeoNEI Exporter").warn("Could not initialize NEI's fluid adapters: {}",
                        CaptureRows.describe(failure));
                return false;
            }
        }
    }

    private static boolean hasAuxiliaryStacks() {
        try {
            ICraftingHandler.class.getMethod("getAuxiliaryStacks", int.class);
            return true;
        } catch (NoSuchMethodException olderNei) {
            return false;
        }
    }
}
