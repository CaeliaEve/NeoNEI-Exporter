package com.neonei.exporter.capture;

import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.TemplateRecipeHandler;
import com.google.gson.JsonPrimitive;
import net.minecraftforge.fluids.FluidStack;

import java.util.Collections;

final class GendustryRecipeAdapter extends NeiRecipeEnrichment {
    static final GendustryRecipeAdapter INSTANCE = new GendustryRecipeAdapter();
    private static final String PREFIX = "net.bdew.gendustry.nei.";

    @Override public String name() { return "gendustry"; }

    @Override String machine(String className) {
        if (!className.startsWith(PREFIX)) return null;
        return switch (className.substring(PREFIX.length())) {
            case "SamplerHandler" -> "sampler";
            case "ExtractorHandler" -> "extractor";
            case "MutatronHandler" -> "mutatron";
            case "LiquifierHandler" -> "liquifier";
            case "MutagenProducerHandler" -> "mutagen_producer";
            case "TransposerHandler" -> "transposer";
            default -> null;
        };
    }

    @Override void project(String machine, ICraftingHandler handler, int index, RecipeRow row, CaptureRows rows)
            throws Exception {
        super.project(machine, handler, index, row, rows);
        Object cached = ((TemplateRecipeHandler) handler).arecipes.get(index);
        String category = categoryId(handler);
        rows.attempt("recipes", category, index, "gendustry_components", () -> {
            projectComponents(machine, cached, row);
            return null;
        }, null);
        if ("mutatron".equals(machine)) rows.attempt("recipes", category, index, "gendustry_mutation_requirements",
                () -> {
                    Object mutation = call(cached, "mutation");
                    if (mutation != null) {
                        Class<?> type = Class.forName("forestry.api.genetics.IMutation", false,
                                handler.getClass().getClassLoader());
                        appendRequirements(call(handler, "getMutationRequirementsDisplay", type, mutation), row);
                    }
                    return null;
                }, null);
    }

    static void projectComponents(String machine, Object cached, RecipeRow row) throws ReflectiveOperationException {
        row.properties.addProperty("machine", machine);
        scalaList(call(cached, "components"), component -> {
            switch (component.getClass().getSimpleName()) {
                case "FluidComponent" -> {
                    if (field(component, "fStack") instanceof FluidStack fluid) {
                        switch (machine) {
                            case "mutatron" -> row.fluidInput(Collections.singletonList(fluid));
                            case "extractor", "liquifier", "mutagen_producer" -> row.fluidOutput(fluid);
                            default -> { }
                        }
                    }
                }
                case "PowerComponent" -> {
                    if (field(component, "power") instanceof Number power && Float.isFinite(power.floatValue())) {
                        row.properties.addProperty("energyMj", power.floatValue());
                        row.properties.addProperty("energyRf", Math.round(power.floatValue() * 10f));
                    }
                }
                default -> { }
            }
        });
    }

    static void appendRequirements(Object requirements, RecipeRow row) throws ReflectiveOperationException {
        scalaList(requirements, entry -> {
            if (entry instanceof String text && !text.trim().isEmpty()) row.notes.add(new JsonPrimitive(text));
        });
    }

    @FunctionalInterface
    private interface Component {
        void accept(Object value) throws ReflectiveOperationException;
    }

    private static void scalaList(Object list, Component visit) throws ReflectiveOperationException {
        for (Object node = list; Boolean.FALSE.equals(call(node, "isEmpty")); node = call(node, "tail")) {
            Object entry = call(node, "head");
            if (entry != null) visit.accept(entry);
        }
    }
}
