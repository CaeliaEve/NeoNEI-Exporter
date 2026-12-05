package com.neonei.exporter.capture;

import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTank;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class BinnieRecipeAdapter extends NeiRecipeEnrichment {
    static final BinnieRecipeAdapter INSTANCE = new BinnieRecipeAdapter();
    private static final String GENETICS = "binnie.genetics.nei.";
    private static final Set<String> MACHINES = Set.of("Incubator", "Genepool", "Analyzer", "Isolator",
            "Acclimatiser", "Inoculator", "Splicer");
    private static final String SUFFIX = "RecipeHandler";

    @Override public String name() { return "binnie"; }

    @Override String machine(String className) {
        if ("binnie.extratrees.nei.NEIHandlerLumbermill".equals(className)) return "lumbermill";
        if (!className.startsWith(GENETICS) || !className.endsWith(SUFFIX)) return null;
        String name = className.substring(GENETICS.length(), className.length() - SUFFIX.length());
        return MACHINES.contains(name) ? name.toLowerCase(Locale.ROOT) : null;
    }

    @Override boolean otherStacksAreOutputs(String machine) { return "lumbermill".equals(machine); }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row)
            throws ReflectiveOperationException {
        row.properties.addProperty("machine", machine);
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (call(cached, "getFluidTanks") instanceof Iterable<?> tanks) {
            for (Object tank : tanks) projectTank(tank, seen, row);
        }
        projectTank(call(cached, "getFluidTank"), seen, row);
        switch (machine) {
            case "incubator" -> {
                for (String property : List.of("lossChance", "tickChance")) {
                    if (field(cached, property) instanceof String text && !text.isEmpty())
                        row.properties.addProperty(property, text);
                }
            }
            case "acclimatiser" -> {
                number(row, "effect", field(cached, "effect"));
                if (field(cached, "type") instanceof Enum<?> type)
                    row.properties.addProperty("toleranceType", type.name().toLowerCase(Locale.ROOT));
            }
            default -> { }
        }
    }

    private static void projectTank(Object positioned, Set<Object> seen, RecipeRow row)
            throws ReflectiveOperationException {
        if (positioned == null || !seen.add(positioned)) return;
        List<FluidStack> fluids = new ArrayList<>();
        if (field(positioned, "tanks") instanceof FluidTank[] tanks) {
            for (FluidTank tank : tanks) if (tank != null) addFluid(fluids, tank.getFluid());
        }
        if (fluids.isEmpty()) addFluid(fluids, tankFluid(positioned));
        if (fluids.isEmpty()) return;
        if (field(positioned, "position") instanceof Rectangle bounds && bounds.x >= 83) {
            for (FluidStack fluid : fluids) row.fluidOutput(fluid);
        } else {
            row.fluidInput(fluids);
        }
    }

    private static void addFluid(List<FluidStack> fluids, FluidStack fluid) {
        if (fluid != null && fluid.amount > 0 && fluids.stream().noneMatch(fluid::isFluidStackIdentical))
            fluids.add(fluid);
    }
}
