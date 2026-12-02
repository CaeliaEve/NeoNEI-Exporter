package com.neonei.exporter.capture;

import codechicken.nei.recipe.ICraftingHandler;

import java.util.Collection;
import java.util.List;
import java.util.Set;

final class TConstructRecipeAdapter extends NeiRecipeEnrichment {
    static final TConstructRecipeAdapter INSTANCE = new TConstructRecipeAdapter();
    private static final Set<String> MACHINES = Set.of("CastingTable", "CastingBasin", "Melting", "Alloying");

    @Override public String name() { return "tconstruct"; }
    @Override String machine(String className) { return match(className, "tconstruct.plugins.nei.RecipeHandler", MACHINES); }

    @Override Collection<?> sourceRecipes(String machine, ICraftingHandler handler) throws ReflectiveOperationException {
        if (!casting(machine)) return List.of();
        // The all-recipes loader appends one cache entry per CastingRecipe, preserving registry order.
        Object recipes = call(handler, "getCastingRecipes");
        return recipes instanceof Collection<?> list ? list : List.of();
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row) throws ReflectiveOperationException {
        // These handlers expose molten stacks through PositionedStack.Tank in the base NEI projection.
        if ("Melting".equals(machine)) number(row, "temperature", field(cached, "temperature"));
        if (casting(machine) && field(source, "consumeCast") instanceof Boolean consume)
            row.properties.addProperty("consumeCast", consume);
    }

    private static boolean casting(String machine) { return "CastingTable".equals(machine) || "CastingBasin".equals(machine); }
}
