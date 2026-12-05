package com.neonei.exporter.capture;

import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.TemplateRecipeHandler;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTank;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/** An optional handler's extra data is read after projecting its ordinary NEI recipe. */
abstract class NeiRecipeEnrichment implements RecipeAdapter {
    private record Projection(GenericNeiAdapter.Loaded loaded, List<?> sources) {}

    @Override public final String categoryId(ICraftingHandler handler) { return new GenericNeiAdapter().categoryId(handler); }

    @Override public void collect(ICraftingHandler handler, RecipeEmitContext emit) throws Exception {
        String machine = machine(handler.getClass().getName());
        var projection = emit.prepare(rows -> {
            var loaded = GenericNeiAdapter.load(handler, emit.category(), rows);
            if (loaded == null) return null;
            List<?> sources = rows.attempt("recipes", emit.category(), -1, name() + "_source_recipes",
                    () -> new ArrayList<>(sourceRecipes(machine, loaded.handler())), List.of());
            return new Projection(loaded, sources.size() == loaded.count() ? sources : List.of());
        });
        if (projection == null) return;
        var loaded = projection.loaded();
        emit.emit(loaded.count(), (index, row, rows) -> {
            var nei = loaded.handler();
            project(machine, nei, index, row, rows);
            rows.attempt("recipes", emit.category(), index, name() + "_enrichment", () -> {
                Object cached = ((TemplateRecipeHandler) nei).arecipes.get(index);
                Object source = projection.sources().isEmpty() ? null : projection.sources().get(index);
                enrich(machine, cached, source, row);
                return null;
            }, null);
        });
    }

    abstract String machine(String className);

    void project(String machine, ICraftingHandler nei, int index, RecipeRow row, CaptureRows rows) throws Exception {
        project(machine, nei, index, row);
    }

    void project(String machine, ICraftingHandler nei, int index, RecipeRow row) throws Exception {
        GenericNeiAdapter.project(nei, index, row, nei.getIngredientStacks(index), stack -> true,
                otherStacksAreOutputs(machine));
    }

    @Override public final boolean supports(ICraftingHandler handler) { return machine(handler.getClass().getName()) != null; }

    void enrich(String machine, Object cached, Object source, RecipeRow row) throws Exception {}

    Collection<?> sourceRecipes(String machine, ICraftingHandler handler) throws ReflectiveOperationException {
        return List.of();
    }

    boolean otherStacksAreOutputs(String machine) { return false; }

    static String match(String className, String prefix, Set<String> names) {
        if (!className.startsWith(prefix)) return null;
        String suffix = className.substring(prefix.length());
        return names.contains(suffix) ? suffix : null;
    }

    static Object field(Object value, String name) throws ReflectiveOperationException {
        if (value == null) return null;
        for (Class<?> type = value.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(value);
            } catch (NoSuchFieldException absent) { /* Try inherited cache fields. */ }
        }
        return null;
    }

    static Object call(Object value, String name) throws ReflectiveOperationException {
        if (value == null) return null;
        try {
            var method = value.getClass().getMethod(name);
            method.setAccessible(true);
            return method.invoke(value);
        } catch (NoSuchMethodException absent) {
            return null;
        }
    }

    static Object call(Object value, String name, Class<?> parameter, Object argument)
            throws ReflectiveOperationException {
        var method = value.getClass().getMethod(name, parameter);
        method.setAccessible(true);
        return method.invoke(value, argument);
    }

    static Object staticField(ICraftingHandler handler, String owner, String name)
            throws ReflectiveOperationException {
        Class<?> type = Class.forName(owner, false, handler.getClass().getClassLoader());
        return staticField(type, name);
    }

    static Object staticField(Class<?> type, String name) throws ReflectiveOperationException {
        return type.getField(name).get(null);
    }

    static Object staticCall(ICraftingHandler handler, String owner, String name)
            throws ReflectiveOperationException {
        Class<?> type = Class.forName(owner, false, handler.getClass().getClassLoader());
        return type.getMethod(name).invoke(null);
    }

    static void grid(RecipeRow row, Object ingredients, boolean shaped, int size, int left, int top) {
        if (ingredients instanceof List<?> stacks) {
            Integer[] slots = RecipeGrid.slots(stacks, size, size, left, top, 18, 18);
            if (slots != null) row.grid(size, size, shaped, slots);
        }
    }

    static FluidStack tankFluid(Object positioned) throws ReflectiveOperationException {
        return field(positioned, "tank") instanceof FluidTank tank ? tank.getFluid() : null;
    }

    static void number(RecipeRow row, String property, Object value) {
        if (value instanceof Number n) row.properties.addProperty(property, n);
    }

    static FluidStack amount(FluidStack source, int amount) {
        FluidStack copy = source.copy();
        copy.amount = amount;
        return copy;
    }
}
