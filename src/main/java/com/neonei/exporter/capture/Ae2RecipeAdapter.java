package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import com.google.common.base.Optional;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class Ae2RecipeAdapter extends NeiRecipeEnrichment {
    static final Ae2RecipeAdapter INSTANCE = new Ae2RecipeAdapter();
    private static final String PREFIX = "appeng.integration.modules.NEIHelpers.";
    private static final String WORLD = "world";
    private static final String WCT_SHAPED =
            "net.p455w0rd.wirelesscraftingterminal.integration.modules.NEIHelpers.NEIAEShapedRecipeHandler";

    @Override public String name() { return "ae2"; }

    @Override String machine(String className) {
        if (WCT_SHAPED.equals(className)) return "shaped";
        if (!className.startsWith(PREFIX)) return null;
        return switch (className.substring(PREFIX.length())) {
            case "NEIAEShapedRecipeHandler" -> "shaped";
            case "NEIAEShapelessRecipeHandler" -> "shapeless";
            case "NEIFacadeRecipeHandler" -> "facade";
            case "NEIInscriberRecipeHandler" -> "inscriber";
            case "NEIWorldCraftingHandler" -> WORLD;
            default -> null;
        };
    }

    @Override public void collect(ICraftingHandler handler, RecipeEmitContext emit) throws Exception {
        if (!WORLD.equals(machine(handler.getClass().getName()))) {
            super.collect(handler, emit);
            return;
        }
        List<ItemStack> targets = emit.snapshot(rows -> worldTargets(handler, emit.category(), rows));
        emit.emitItemQueries(handler, targets, (loaded, index, row, rows) -> {
            GenericNeiAdapter.project(loaded, index, row);
            enrichWorld(loaded, index, row, emit.category(), rows);
        }, Ae2RecipeAdapter::worldKey);
    }

    private static List<ItemStack> worldTargets(ICraftingHandler handler, String category, CaptureRows rows)
            throws Exception {
        Class<?> definition = Class.forName("appeng.api.definitions.IItemDefinition", false,
                handler.getClass().getClassLoader());
        Method maybeStack = definition.getMethod("maybeStack", int.class);
        Object definitions = call(staticCall(handler, "appeng.api.AEApi", "instance"), "definitions");
        List<ItemStack> targets = new ArrayList<>();
        for (String group : List.of("materials", "blocks")) {
            Object registry = rows.attempt("recipes", category, -1, "ae2_" + group,
                    () -> call(definitions, group), null);
            if (registry == null) continue;
            Method[] methods = registry.getClass().getMethods();
            Arrays.sort(methods, Comparator.comparing(Method::getName));
            for (Method method : methods) {
                if (method.isBridge() || method.getParameterCount() != 0
                        || !definition.isAssignableFrom(method.getReturnType())) continue;
                ItemStack target = rows.attempt("recipes", category, -1, "ae2_definition_" + method.getName(), () -> {
                    method.setAccessible(true);
                    Object value = method.invoke(registry);
                    if (value != null && maybeStack.invoke(value, 1) instanceof Optional<?> optional
                            && optional.isPresent() && optional.get() instanceof ItemStack stack) return stack.copy();
                    return null;
                }, null);
                if (target != null) targets.add(target);
            }
        }
        return targets;
    }

    static void enrichWorld(Object loaded, int index, RecipeRow row, String category, CaptureRows rows)
            throws Exception {
        row.properties.addProperty("worldCrafting", true);
        Set<String> notes = new LinkedHashSet<>();
        // The 2.9.2 handler's foreground renderer looks up the recipe's definition in this map.
        addNotes(notes, rows.attempt("recipes", category, index, "ae2_world_details", () -> {
            if (optionalField(loaded, "offsets") instanceof List<?> offsets && index < offsets.size()
                    && optionalField(loaded, "details") instanceof Map<?, ?> details) return details.get(offsets.get(index));
            return null;
        }, null));
        for (String name : List.of("message", "text", "description", "displayStrings")) {
            addNotes(notes, optionalField(loaded, name));
        }
        for (String note : notes) row.notes.add(new JsonPrimitive(note));
    }

    private static Object optionalField(Object target, String name) {
        if (target == null) return null;
        try {
            return field(target, name);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static void addNotes(Set<String> notes, Object value) {
        if (value instanceof String text && !text.trim().isEmpty()) notes.add(text);
        else if (value instanceof String[] strings) addNotes(notes, Arrays.asList(strings));
        else if (value instanceof Iterable<?> strings) {
            for (Object entry : strings) if (entry instanceof String text && !text.trim().isEmpty()) notes.add(text);
        }
    }

    static JsonObject worldKey(RecipeRow row) {
        return CaptureRows.object("inputs", row.json().get("inputs"), "outputs", row.json().get("outputs"),
                "notes", row.notes);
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
        if ("facade".equals(machine)) {
            row.properties.addProperty("machine", "facade");
            grid(row, ingredients, true, 3, 25, 6);
            return;
        }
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
