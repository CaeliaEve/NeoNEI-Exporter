package com.neonei.exporter.capture;

import codechicken.nei.recipe.ICraftingHandler;
import net.minecraftforge.fluids.FluidStack;

import java.util.Collection;
import java.util.List;
import java.util.Set;

final class EnderIoRecipeAdapter extends NeiRecipeEnrichment {
    static final EnderIoRecipeAdapter INSTANCE = new EnderIoRecipeAdapter();
    private static final Set<String> MACHINES = Set.of(
            "SagMill", "AlloySmelter", "SliceAndSplice", "SoulBinder", "Vat", "Enchanter");

    @Override public String name() { return "enderio"; }
    @Override String machine(String className) {
        String suffix = "RecipeHandler";
        return className.endsWith(suffix)
                ? match(className.substring(0, className.length() - suffix.length()), "crazypants.enderio.nei.", MACHINES)
                : null;
    }

    @Override boolean otherStacksAreOutputs(String machine) { return "SagMill".equals(machine); }

    @Override Collection<?> sourceRecipes(String machine, ICraftingHandler handler) throws ReflectiveOperationException {
        if (!"SagMill".equals(machine)) return List.of();
        // loadCraftingRecipes adds each manager entry in order; MillRecipe drops its bonus type.
        Class<?> manager = Class.forName("crazypants.enderio.machine.crusher.CrusherRecipeManager", false,
                handler.getClass().getClassLoader());
        Object recipes = call(manager.getMethod("getInstance").invoke(null), "getRecipes");
        return recipes instanceof Collection<?> list ? list : List.of();
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row) throws ReflectiveOperationException {
        Object energy = field(cached, "energy");
        number(row, "energyRf", energy);
        if ("SagMill".equals(machine)) {
            if (field(cached, "outputChance") instanceof float[] chances) row.outputChances(chances);
            if (call(source, "getBonusType") instanceof Enum<?> bonus
                    && energy != null && energy.equals(call(source, "getEnergyRequired")))
                row.properties.addProperty("bonusType", bonus.name());
        }
        if ("Vat".equals(machine)) {
            FluidStack input = vatFluid(cached, "inFluid", "getInputFluidAmount");
            if (input != null) row.fluidInput(List.of(input));
            row.fluidOutput(vatFluid(cached, "result", "getResultFluidAmount"));
        }
    }

    static FluidStack vatFluid(Object cached, String field, String amountMethod) throws ReflectiveOperationException {
        if (!(field(cached, field) instanceof FluidStack fluid)) return null;
        Object quantity = call(cached, amountMethod);
        return quantity instanceof Number n ? amount(fluid, n.intValue()) : fluid.copy();
    }
}
