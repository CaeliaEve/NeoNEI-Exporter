package com.neonei.exporter.capture;

import codechicken.nei.recipe.ICraftingHandler;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class RailcraftRecipeAdapter extends NeiRecipeEnrichment {
    static final RailcraftRecipeAdapter INSTANCE = new RailcraftRecipeAdapter();
    private static final Set<String> MACHINES = Set.of(
            "CokeOven", "BlastFurnace", "RollingMachineShaped", "RollingMachineShapeless", "RockCrusher");

    @Override public String name() { return "railcraft"; }

    @Override String machine(String className) {
        return match(className, "tonius.neiintegration.mods.railcraft.RecipeHandler", MACHINES);
    }

    @Override Collection<?> sourceRecipes(String machine, ICraftingHandler handler)
            throws ReflectiveOperationException {
        if (!"RockCrusher".equals(machine)) return List.of();
        Object manager = staticField(handler, "mods.railcraft.api.crafting.RailcraftCraftingManager", "rockCrusher");
        // NEI only keeps the chance in a localized tooltip; read the same native list in the same order.
        return call(manager, "getRecipes") instanceof List<?> recipes
                ? recipes.stream().filter(Objects::nonNull).toList() : List.of();
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row)
            throws ReflectiveOperationException {
        switch (machine) {
            case "CokeOven", "BlastFurnace" -> {
                if (field(cached, "cookTime") instanceof Number ticks) row.duration(ticks.longValue());
                if ("CokeOven".equals(machine)) row.fluidOutput(tankFluid(field(cached, "fluidOutput")));
            }
            case "RollingMachineShaped" -> grid(row, field(cached, "inputs"), true, 3, 25, 8);
            case "RollingMachineShapeless" -> grid(row, field(cached, "inputs"), false, 3, 25, 6);
            case "RockCrusher" -> {
                if (!(field(cached, "outputs") instanceof List<?> displayed)
                        || !(call(source, "getOutputs") instanceof List<?> outputs)) return;
                float[] chances = new float[Math.min(displayed.size(), outputs.size())];
                for (int slot = 0; slot < chances.length; slot++) {
                    Object entry = outputs.get(slot);
                    chances[slot] = entry instanceof Map.Entry<?, ?> pair && pair.getValue() instanceof Number chance
                            ? chance.floatValue() : Float.NaN;
                }
                row.outputChances(chances);
            }
            default -> { }
        }
    }
}
