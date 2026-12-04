package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import gregtech.GTMod;
import gregtech.api.objects.GTUODimension;
import gregtech.api.objects.GTUOFluid;
import gtneioreplugin.util.DimensionHelper;
import gtneioreplugin.util.GT5UndergroundFluidHelper;
import net.minecraft.util.StatCollector;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static com.neonei.exporter.capture.CaptureRows.object;

final class GtUndergroundFluidCollector {
    private static final String DOMAIN = "gt_underground_fluids";

    private record Registry(List<Map.Entry<String, GTUODimension>> dimensions, Method numeric, Method alias) {}

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        Registry registry = session.game(rows -> rows.attempt(DOMAIN, "gregtech", -1, "registry", () -> {
            var dimensions = new TreeMap<>(GTMod.proxy.mUndergroundOil.getDimensionList());
            return new Registry(new ArrayList<>(dimensions.entrySet()), mapper("getDimensionFromID", int.class),
                    mapper("getDimensionForEdgeCase", String.class));
        }, null));
        if (registry == null) return;
        session.batches(DOMAIN, registry.dimensions.size(), localeOnly ? 128 : 16, (index, rows) -> {
            var dimension = registry.dimensions.get(index);
            String id = dimension.getKey();
            String internal = rows.attempt(DOMAIN, id, index, "dimension_mapping", () -> internal(registry, id), id);
            DomainRows.capture(rows, DOMAIN, id, index, localeOnly, () -> localizedName(id, internal),
                    name -> record(id, internal, name, dimension.getValue(), index, rows));
        });
    }

    private static Method mapper(String name, Class<?> argument) throws ReflectiveOperationException {
        var method = GT5UndergroundFluidHelper.class.getDeclaredMethod(name, argument);
        method.setAccessible(true);
        return method;
    }

    private static String internal(Registry registry, String id) throws Exception {
        String abbr;
        try {
            abbr = (String) registry.numeric.invoke(null, Integer.parseInt(id));
        } catch (NumberFormatException named) {
            abbr = (String) registry.alias.invoke(null, id);
        }
        if (abbr != null) return DimensionHelper.getFullName(abbr);
        for (var dimension : DimensionHelper.getAllDim()) {
            if (id.equalsIgnoreCase(dimension.trimmedName()) || id.equalsIgnoreCase(dimension.internalName())
                    || id.equalsIgnoreCase(dimension.fullName())) return dimension.internalName();
        }
        return id;
    }

    private static String localizedName(String id, String internal) {
        String key = DimensionHelper.getDimUnlocalizedName(internal);
        if (StatCollector.canTranslate(key)) return DimensionHelper.getDimLocalizedName(internal);
        for (var dimension : DimensionHelper.getAllDim())
            if (internal.equals(dimension.internalName())) return dimension.trimmedName();
        return id;
    }

    static JsonObject record(String id, String internal, String name, GTUODimension dimension, int index,
                                     CaptureRows rows) throws Exception {
        var fluids = new TreeMap<>(dimension.getFluids());
        long totalWeight = fluids.values().stream().mapToLong(fluid -> fluid.Chance).sum();
        Set<String> links = new TreeSet<>();
        JsonArray entries = new JsonArray();
        StringBuilder search = new StringBuilder(id).append(' ').append(internal).append(' ').append(name);
        for (var configuration : fluids.entrySet()) {
            JsonObject entry = rows.attempt(DOMAIN, id, index, "fluid", () -> {
                GTUOFluid settings = configuration.getValue();
                Fluid fluid = FluidRegistry.getFluid(configuration.getKey());
                if (fluid == null) return null; // The NEI handler also skips unregistered fluids.
                FluidStack stack = new FluidStack(fluid, 1);
                String key = StackSerializer.fluid(stack).key();
                links.add(key);
                search.append(' ').append(key).append(' ').append(rows.attempt(DOMAIN, id, index,
                        "fluid_name", () -> fluid.getLocalizedName(stack), configuration.getKey()));
                return object("fluid", key, "minYield", settings.MinAmount, "maxYield", settings.MaxAmount,
                        "chance", chance(settings.Chance, totalWeight), "weight", settings.Chance,
                        "decreasePerOperation", settings.DecreasePerOperationAmount);
            }, null);
            if (entry != null) entries.add(entry);
        }
        return DomainRows.record(DOMAIN, id, name, search.toString(), links,
                object("dimensionId", id, "dimensionName", name, "fluids", entries));
    }

    static int chance(int weight, long totalWeight) {
        return totalWeight <= 0 ? 0 : (int) (weight * 10000L / totalWeight);
    }
}
