package com.neonei.exporter.capture;

import java.awt.Rectangle;
import java.util.List;
import java.util.Set;

final class BuildCraftRecipeAdapter extends NeiRecipeEnrichment {
    static final BuildCraftRecipeAdapter INSTANCE = new BuildCraftRecipeAdapter();
    private static final Set<String> MACHINES = Set.of("AssemblyTable", "IntegrationTable", "Refinery");

    @Override public String name() { return "buildcraft"; }

    @Override String machine(String className) {
        return match(className, "buildcraft.compat.nei.RecipeHandler", MACHINES);
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row)
            throws ReflectiveOperationException {
        // The refinery tile debits the native recipe energyCost once after its craftingTime delay.
        number(row, "energyRf", field(cached, "energy"));
        if (!"Refinery".equals(machine)) return;
        if (field(cached, "time") instanceof Number ticks) row.duration(ticks.longValue());
        if (field(cached, "tanks") instanceof List<?> tanks) for (Object tank : tanks) {
            if (!(field(tank, "position") instanceof Rectangle slot) || slot.y != 23) continue;
            var fluid = tankFluid(tank);
            if (fluid == null) continue;
            switch (slot.x) {
                case 33, 121 -> row.fluidInput(List.of(fluid));
                case 77 -> row.fluidOutput(fluid);
                default -> { }
            }
        }
    }
}
