package com.neonei.exporter.capture;

import net.minecraftforge.fluids.FluidStack;

import java.util.List;

final class Ic2RecipeAdapter extends NeiRecipeEnrichment {
    static final Ic2RecipeAdapter INSTANCE = new Ic2RecipeAdapter();
    private static final String PREFIX = "ic2.neiIntegration.core.recipehandler.";

    @Override public String name() { return "ic2"; }

    @Override String machine(String className) {
        if (!className.startsWith(PREFIX)) return null;
        return switch (className.substring(PREFIX.length())) {
            case "ScrapboxRecipeHandler" -> "scrapbox";
            case "FluidCannerRecipeHandler" -> "fluid_canner";
            case "SolidCannerRecipeHandler" -> "solid_canner";
            default -> null;
        };
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row)
            throws ReflectiveOperationException {
        row.properties.addProperty("machine", machine);
        if ("scrapbox".equals(machine) && field(cached, "chance") instanceof Number number) {
            float fraction = number.floatValue();
            if (Float.isFinite(fraction) && fraction > 0)
                row.outputChances(new float[]{Math.max(0.0001f, fraction)});
        } else if ("fluid_canner".equals(machine)) {
            if (field(cached, "fluidInput") instanceof FluidStack in && in.amount > 0) row.fluidInput(List.of(in));
            if (field(cached, "fluidOutput") instanceof FluidStack out && out.amount > 0) row.fluidOutput(out);
        }
    }
}
