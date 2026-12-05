package com.neonei.exporter.capture;

import codechicken.nei.recipe.FurnaceRecipeHandler;
import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.ShapedRecipeHandler;
import codechicken.nei.recipe.ShapelessRecipeHandler;
import com.google.gson.JsonArray;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.relauncher.ReflectionHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraftforge.oredict.ShapedOreRecipe;
import net.minecraftforge.oredict.ShapelessOreRecipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class VanillaCraftingAdapter implements RecipeAdapter {
    private static final NeiRecipeEnrichment FUEL = new NeiRecipeEnrichment() {
        @Override public String name() { return "vanilla_crafting"; }
        @Override String machine(String className) {
            return "codechicken.nei.recipe.FuelRecipeHandler".equals(className) ? "fuel" : null;
        }
        @Override void enrich(String machine, Object cached, Object source, RecipeRow row)
                throws ReflectiveOperationException {
            enrichFuel(cached, row);
        }
    };

    @Override public String name() { return "vanilla_crafting"; }

    @Override
    public boolean supports(ICraftingHandler handler) {
        Class<?> type = handler.getClass();
        return type == ShapedRecipeHandler.class || type == ShapelessRecipeHandler.class
                || type == FurnaceRecipeHandler.class || FUEL.supports(handler)
                || (furnaceType(type.getName()) != null && Loader.isModLoaded("etfuturum"));
    }

    @Override
    public String categoryId(ICraftingHandler handler) {
        if (FUEL.supports(handler)) return FUEL.categoryId(handler);
        if (furnaceType(handler.getClass().getName()) != null) return new GenericNeiAdapter().categoryId(handler);
        if (handler instanceof FurnaceRecipeHandler) return "smelting";
        return handler instanceof ShapelessRecipeHandler ? "crafting.shapeless" : "crafting.shaped";
    }

    @Override
    public void collect(ICraftingHandler handler, RecipeEmitContext emit) throws Exception {
        if (FUEL.supports(handler)) {
            FUEL.collect(handler, emit);
            return;
        }
        String furnace = furnaceType(handler.getClass().getName());
        if (furnace != null) {
            var loaded = emit.prepare(rows -> GenericNeiAdapter.load(handler, emit.category(), rows));
            if (loaded != null)
                emit.emit(loaded.count(), (index, row) -> projectFurnace(loaded.handler(), index, row, furnace));
            return;
        }
        if (handler instanceof FurnaceRecipeHandler) {
            List<Map.Entry<ItemStack, ItemStack>> smelting = emit.snapshot(rows -> smelting());
            emit.emit(smelting, (entry, row) -> {
                ingredient(row, 0, entry.getKey());
                result(row, entry.getValue());
            });
            return;
        }
        // Read the same native recipe types as NEI, without building a full GUI recipe cache in one tick.
        boolean shaped = !(handler instanceof ShapelessRecipeHandler);
        List<IRecipe> crafting = emit.snapshot(rows -> crafting(shaped));
        emit.emit(crafting, (recipe, row) -> {
            Integer[] grid = new Integer[9];
            if (recipe instanceof ShapedRecipes vanilla) {
                shaped(row, grid, vanilla.recipeWidth, vanilla.recipeHeight, vanilla.recipeItems);
            } else if (recipe instanceof ShapedOreRecipe forge) {
                int width = ReflectionHelper.getPrivateValue(ShapedOreRecipe.class, forge, "width");
                int height = ReflectionHelper.getPrivateValue(ShapedOreRecipe.class, forge, "height");
                shaped(row, grid, width, height, forge.getInput());
            } else if (recipe instanceof ShapelessRecipes vanilla) {
                shapeless(row, grid, vanilla.recipeItems);
            } else if (recipe instanceof ShapelessOreRecipe forge) {
                shapeless(row, grid, forge.getInput());
            }
            row.grid(shaped, grid);
            result(row, recipe.getRecipeOutput());
        });
    }

    static String furnaceType(String className) {
        return switch (className) {
            case "ganymedes01.etfuturum.compat.nei.BlastFurnaceRecipeHandler" -> "blast_furnace";
            case "ganymedes01.etfuturum.compat.nei.SmokerRecipeHandler" -> "smoker";
            default -> null;
        };
    }

    static void projectFurnace(ICraftingHandler handler, int index, RecipeRow row, String furnace) {
        GenericNeiAdapter.project(handler, index, row);
        row.duration(100);
        row.properties.addProperty("furnaceType", furnace);
    }

    static void enrichFuel(Object cached, RecipeRow row) throws ReflectiveOperationException {
        row.properties.addProperty("type", "fuel");
        // The input/result pair is a cycling example, not a recipe supplied by this fuel.
        row.properties.addProperty("fake", true);
        if (NeiRecipeEnrichment.field(NeiRecipeEnrichment.field(cached, "fuel"), "burnTime") instanceof Number ticks) {
            row.properties.addProperty("burnTimeTicks", ticks);
            row.duration(ticks.longValue());
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map.Entry<ItemStack, ItemStack>> smelting() {
        Map<ItemStack, ItemStack> nativeRecipes = FurnaceRecipes.smelting().getSmeltingList();
        return new ArrayList<>(nativeRecipes.entrySet());
    }

    private static List<IRecipe> crafting(boolean shaped) {
        List<IRecipe> recipes = new ArrayList<>();
        List<?> registered = CraftingManager.getInstance().getRecipeList();
        synchronized (registered) {
            for (Object entry : registered) {
                if (shaped ? entry instanceof ShapedRecipes || entry instanceof ShapedOreRecipe
                        : entry instanceof ShapelessRecipes || entry instanceof ShapelessOreRecipe) {
                    recipes.add((IRecipe) entry);
                }
            }
        }
        return recipes;
    }

    private static void shaped(RecipeRow row, Integer[] grid, int width, int height, Object[] stacks) {
        if (width < 1 || height < 1 || width > 3 || height > 3) {
            throw new IllegalArgumentException("Crafting dimensions do not fit a 3x3 grid");
        }
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int cell = y * 3 + x;
            if (ingredient(row, cell, stacks[y * width + x])) grid[cell] = cell;
        }
    }

    private static void shapeless(RecipeRow row, Integer[] grid, List<?> stacks) {
        if (stacks.size() > grid.length) throw new IllegalArgumentException("Too many shapeless ingredients");
        for (int slot = 0; slot < stacks.size(); slot++) {
            if (ingredient(row, slot, stacks.get(slot))) grid[slot] = slot;
        }
    }

    private static boolean ingredient(RecipeRow row, int slot, Object source) {
        JsonArray choices = new JsonArray();
        if (source instanceof ItemStack item) choices.add(GenericNeiAdapter.itemChoice(item, 10000, true));
        else if (source instanceof Iterable<?> ore) for (Object candidate : ore) {
            if (candidate instanceof ItemStack item) choices.add(GenericNeiAdapter.itemChoice(item, 10000, true));
        }
        row.input(slot, "item", choices);
        return choices.size() > 0;
    }

    private static void result(RecipeRow row, ItemStack stack) {
        stack = stack.copy();
        row.output(0, "item", StackSerializer.item(stack).key(), stack.stackSize, 10000, "result");
    }
}
