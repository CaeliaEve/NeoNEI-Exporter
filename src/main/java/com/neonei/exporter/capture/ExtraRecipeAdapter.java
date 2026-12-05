package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ExtraRecipeAdapter implements RecipeAdapter {
    static final ExtraRecipeAdapter EXTRA_UTILS = new ExtraRecipeAdapter("extrautils",
            Set.of("com.rwtema.extrautils.nei.SoulHandler"));
    static final ExtraRecipeAdapter AMUN_RA = new ExtraRecipeAdapter("amunra", Set.of(
            "de.katzenpapst.amunra.nei.recipehandler.ARCircuitFab",
            "de.katzenpapst.amunra.nei.recipehandler.ARNasaWorkbenchShuttle"));

    private final String name;
    private final Set<String> handlers;

    private ExtraRecipeAdapter(String name, Set<String> handlers) {
        this.name = name;
        this.handlers = handlers;
    }

    @Override public String name() { return name; }
    @Override public boolean supports(ICraftingHandler handler) { return handlers.contains(handler.getClass().getName()); }
    @Override public String categoryId(ICraftingHandler handler) { return new GenericNeiAdapter().categoryId(handler); }

    @Override public void collect(ICraftingHandler handler, RecipeEmitContext emit) throws Exception {
        if (this == EXTRA_UTILS) {
            List<ItemStack> targets = emit.snapshot(rows -> {
                Object soul = NeiRecipeEnrichment.staticField(handler, "com.rwtema.extrautils.ExtraUtils", "soul");
                return soul instanceof Item item ? List.of(new ItemStack(item)) : List.of();
            });
            emit.emitItemQueries(handler, targets, (loaded, index, row, rows) ->
                    GenericNeiAdapter.project(loaded, index, row), null);
            return;
        }
        var loaded = emit.prepare(rows -> GenericNeiAdapter.load(handler, emit.category(), rows));
        if (loaded != null) {
            emit.emit(loaded.count(), (index, row) -> GenericNeiAdapter.project(loaded.handler(), index, row));
            return;
        }
        List<?> recipes = emit.snapshot(rows -> NeiRecipeEnrichment.call(handler, "getRecipes") instanceof Set<?> set
                ? new ArrayList<>(set) : List.of());
        emit.emit(recipes, (recipe, row) -> {
            var entry = (Map.Entry<?, ?>) recipe;
            GenericNeiAdapter.projectInputs(row, 0, (List<?>) entry.getKey(), stack -> true);
            GenericNeiAdapter.positionedOutput(row, 0, (PositionedStack) entry.getValue());
        });
    }
}
