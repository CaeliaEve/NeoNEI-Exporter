package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import com.google.gson.JsonArray;
import forestry.api.recipes.ICarpenterRecipe;
import forestry.api.recipes.ICentrifugeRecipe;
import forestry.api.recipes.IStillRecipe;
import forestry.api.recipes.RecipeManagers;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTank;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

final class ForestryRecipeAdapter extends NeiRecipeEnrichment {
    static final ForestryRecipeAdapter INSTANCE = new ForestryRecipeAdapter();
    private static final Set<String> MACHINES = Set.of(
            "Bottler", "Fermenter", "Carpenter", "Squeezer", "Centrifuge", "Moistener", "Still", "Fabricator");

    @Override public String name() { return "forestry"; }
    @Override String machine(String className) { return match(className, "forestry.factory.recipes.nei.NEIHandler", MACHINES); }

    @Override Collection<?> sourceRecipes(String machine, ICraftingHandler handler) {
        // These handlers' loadAllRecipes methods add one cache entry per manager recipe, in this order.
        return switch (machine) {
            case "Carpenter" -> RecipeManagers.carpenterManager.recipes();
            case "Centrifuge" -> RecipeManagers.centrifugeManager.recipes();
            case "Still" -> RecipeManagers.stillManager.recipes();
            default -> List.of();
        };
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row) throws ReflectiveOperationException {
        if (field(cached, "processingTime") instanceof Number ticks) row.duration(ticks.intValue());
        if (source instanceof ICarpenterRecipe recipe) row.properties.addProperty("packagingTime", recipe.getPackagingTime());
        if (source instanceof ICentrifugeRecipe recipe) row.duration(recipe.getProcessingTime());
        if (source instanceof IStillRecipe recipe) row.properties.addProperty("cycles", recipe.getCyclesPerUnit());

        if ("Carpenter".equals(machine) || "Fabricator".equals(machine)) {
            Integer[] slots = gridSlots(machine, field(cached, "inputs"), field(cached, "ingredientCount"));
            if (slots != null) row.grid(true, slots);
        }
        if (call(cached, "getFluidTanks") instanceof Iterable<?> tanks) for (Object tank : tanks) {
            List<FluidStack> fluids = tankFluids(tank);
            if (fluids.isEmpty()) continue;
            if ("Squeezer".equals(machine) || (("Fermenter".equals(machine) || "Still".equals(machine))
                    && field(tank, "position") instanceof Rectangle bounds && bounds.x == 120)) {
                row.fluidOutput(fluids.get(0));
                // Container recipes cycle alternative outputs in a single tank.
                if (fluids.size() > 1) {
                    JsonArray alternatives = new JsonArray();
                    for (FluidStack fluid : fluids) alternatives.add(CaptureRows.object(
                            "key", StackSerializer.fluid(fluid).key(), "amount", fluid.amount));
                    row.properties.add("fluidOutputAlternatives", alternatives);
                }
            } else if ("Moistener".equals(machine)) {
                // NEI shows a full 10,000 mB tank; the machine drains 1 mB per work tick, at variable speed.
                row.fluidInput(List.of(amount(fluids.get(0), 1)));
                row.properties.addProperty("fluidInputPerWorkTick", true);
            } else {
                row.fluidInput(fluids);
                if ("Fermenter".equals(machine)) row.properties.addProperty("fermentationValue", fluids.get(0).amount);
            }
        }
    }

    static List<FluidStack> tankFluids(Object positioned) throws ReflectiveOperationException {
        if (positioned instanceof FluidStack fluid)
            return fluid.amount > 0 ? List.of(fluid.copy()) : List.of();
        if (field(positioned, "tanks") instanceof FluidTank[] alternatives) {
            var fluids = new ArrayList<FluidStack>();
            for (FluidTank tank : alternatives) {
                FluidStack fluid = tank == null ? null : tank.getFluid();
                if (fluid != null && fluid.amount > 0 && fluids.stream().noneMatch(fluid::isFluidStackIdentical))
                    fluids.add(fluid.copy());
            }
            return fluids;
        }
        if (field(positioned, "tank") instanceof FluidTank tank && tank.getFluid() != null && tank.getFluidAmount() > 0)
            return List.of(tank.getFluid().copy());
        return List.of();
    }

    static Integer[] gridSlots(String machine, Object inputs, Object count) {
        if (!(inputs instanceof List<?> stacks) || !(count instanceof Integer size) || size < 1 || size > stacks.size())
            return null;
        List<PositionedStack> grid = new ArrayList<>();
        for (Object stack : stacks.subList(0, size)) {
            if (!(stack instanceof PositionedStack positioned)) return null;
            grid.add(positioned);
        }
        return RecipeGrid.slots(grid, "Carpenter".equals(machine) ? 5 : 62, 6, 18, 18);
    }
}
