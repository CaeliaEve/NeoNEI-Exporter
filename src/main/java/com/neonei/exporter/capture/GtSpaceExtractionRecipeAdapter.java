package com.neonei.exporter.capture;

import codechicken.nei.item.ItemFluidDisplay;
import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.TemplateRecipeHandler;
import net.minecraftforge.fluids.FluidStack;

/** The space extraction displays use zero-amount icons; the actual yield is in the NEI cache. */
final class GtSpaceExtractionRecipeAdapter extends NeiRecipeEnrichment {
    static final GtSpaceExtractionRecipeAdapter INSTANCE = new GtSpaceExtractionRecipeAdapter();

    @Override public String name() { return "gt5u"; }

    @Override String machine(String className) {
        return switch (className) {
            case "gtnhintergalactic.nei.SpacePumpModuleRecipeHandler" -> "space_pump";
            case "gtnhintergalactic.nei.GasSiphonRecipeHandler" -> "gas_siphon";
            default -> null;
        };
    }

    @Override void project(String machine, ICraftingHandler nei, int index, RecipeRow row) throws Exception {
        var cache = ((TemplateRecipeHandler) nei).arecipes.get(index);
        var result = nei.getResultStack(index);
        if (result == null || result.item == null) throw new IllegalStateException("Missing extraction fluid display");
        var stack = result.item.copy();
        if (!(stack.getItem() instanceof ItemFluidDisplay display))
            throw new IllegalStateException("Unexpected extraction fluid display");
        projectOutput(row, display.getFluid(stack), (Integer) field(cache, "amount"));
        row.properties.addProperty("type", machine);
        // These are extraction lookups. NEI supplies selectors, not a complete crafting recipe.
        row.properties.addProperty("fake", true);
    }

    static void projectOutput(RecipeRow row, FluidStack display, int amount) {
        if (display == null || amount <= 0) throw new IllegalArgumentException("Invalid extraction yield");
        row.fluidOutput(amount(display, amount));
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row) throws Exception {
        if ("space_pump".equals(machine)) {
            number(row, "planetType", field(cached, "planetType"));
            number(row, "gasType", field(cached, "gasType"));
        } else {
            if (field(cached, "planet") instanceof String planet) row.properties.addProperty("planet", planet);
            number(row, "depth", field(cached, "depth"));
            number(row, "baseEuPerTick", field(cached, "eut"));
        }
    }
}
