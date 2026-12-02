package com.neonei.exporter.capture;

import java.util.Set;

final class AvaritiaRecipeAdapter extends NeiRecipeEnrichment {
    static final AvaritiaRecipeAdapter INSTANCE = new AvaritiaRecipeAdapter();
    private static final Set<String> MACHINES = Set.of("Shaped", "Shapeless");

    @Override public String name() { return "avaritia"; }

    @Override String machine(String className) {
        if (!className.endsWith("RecipeHandler")) return null;
        return match(className.substring(0, className.length() - "RecipeHandler".length()),
                "fox.spiteful.avaritia.compat.nei.Extreme", MACHINES);
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row)
            throws ReflectiveOperationException {
        // Both handlers use (3 + 18*x, 3 + 18*y); their ingredient ordering differs.
        grid(row, field(cached, "ingredients"), "Shaped".equals(machine), 9, 3, 3);
    }
}
