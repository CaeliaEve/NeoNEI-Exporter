package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;

import java.util.Collection;
import java.util.List;

final class Ae2RecipeAdapter extends NeiRecipeEnrichment {
    static final Ae2RecipeAdapter INSTANCE = new Ae2RecipeAdapter();
    private static final String PREFIX = "appeng.integration.modules.NEIHelpers.";
    private static final String WCT_SHAPED =
            "net.p455w0rd.wirelesscraftingterminal.integration.modules.NEIHelpers.NEIAEShapedRecipeHandler";

    @Override public String name() { return "ae2"; }

    @Override String machine(String className) {
        if (WCT_SHAPED.equals(className)) return "shaped";
        if (!className.startsWith(PREFIX)) return null;
        return switch (className.substring(PREFIX.length())) {
            case "NEIAEShapedRecipeHandler" -> "shaped";
            case "NEIAEShapelessRecipeHandler" -> "shapeless";
            case "NEIInscriberRecipeHandler" -> "inscriber";
            default -> null;
        };
    }

    @Override Collection<?> sourceRecipes(String machine, ICraftingHandler handler)
            throws ReflectiveOperationException {
        if (!"inscriber".equals(machine)) return List.of();
        Object api = staticCall(handler, "appeng.api.AEApi", "instance");
        // The handler builds one cache entry for each entry in this same registry.
        Object registry = call(call(api, "registries"), "inscriber");
        return call(registry, "getRecipes") instanceof Collection<?> recipes ? recipes : List.of();
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row)
            throws ReflectiveOperationException {
        Object ingredients = field(cached, "ingredients");
        if (!"inscriber".equals(machine)) {
            grid(row, ingredients, "shaped".equals(machine), 3, 25, 6);
            return;
        }
        if (!(ingredients instanceof List<?> stacks) || !(call(source, "getProcessType") instanceof Enum<?> type))
            return;
        switch (type.name()) {
            case "Inscribe" -> {
                row.properties.addProperty("processType", "inscribe");
                for (int slot = 0; slot < stacks.size(); slot++) {
                    if (stacks.get(slot) instanceof PositionedStack stack
                            && stack.relx == 40 && (stack.rely == 5 || stack.rely == 51)) row.keepInput(slot);
                }
            }
            case "Press" -> row.properties.addProperty("processType", "press");
            default -> { }
        }
    }
}
