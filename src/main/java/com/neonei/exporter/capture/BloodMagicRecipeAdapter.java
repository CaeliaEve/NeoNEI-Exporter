package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

final class BloodMagicRecipeAdapter extends NeiRecipeEnrichment {
    static final BloodMagicRecipeAdapter INSTANCE = new BloodMagicRecipeAdapter();
    private static final String MOD_PACKAGE = "WayofTime.alchemicalWizardry.";

    @Override public String name() { return "bloodmagic"; }

    @Override String machine(String className) {
        String prefix = MOD_PACKAGE + "client.nei.NEI";
        if (!className.startsWith(prefix)) return null;
        return switch (className.substring(prefix.length())) {
            case "AltarRecipeHandler" -> "altar";
            case "AlchemyRecipeHandler" -> "alchemy";
            case "BloodOrbShapedHandler" -> "orb_shaped";
            case "BloodOrbShapelessHandler" -> "orb_shapeless";
            case "BindingRitualHandler" -> "binding";
            case "MeteorRecipeHandler" -> "meteor";
            case "CalcinatorHandler" -> "calcinator";
            default -> null;
        };
    }

    @Override Collection<?> sourceRecipes(String machine, ICraftingHandler handler)
            throws ReflectiveOperationException {
        List<Object> sources = new ArrayList<>();
        if ("alchemy".equals(machine)) {
            Object registry = staticField(handler, MOD_PACKAGE + "api.alchemy.AlchemyRecipeRegistry", "recipes");
            if (registry instanceof List<?> recipes) for (Object recipe : recipes) {
                if (call(recipe, "getResult") != null) sources.add(recipe);
            }
        } else if (machine.startsWith("orb_")) {
            String name = "orb_shaped".equals(machine) ? "ShapedBloodOrbRecipe" : "ShapelessBloodOrbRecipe";
            Class<?> type = Class.forName(MOD_PACKAGE + "api.items." + name, false, handler.getClass().getClassLoader());
            // The handlers follow the crafting registry order and skip recipes with empty ore alternatives.
            for (Object recipe : CraftingManager.getInstance().getRecipeList()) {
                if (type.isInstance(recipe) && nativeInputs(recipe).stream()
                        .noneMatch(input -> input instanceof List<?> choices && choices.isEmpty())) sources.add(recipe);
            }
        }
        return sources;
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row)
            throws ReflectiveOperationException {
        row.properties.addProperty("type", machine);
        switch (machine) {
            case "altar" -> {
                number(row, "lpCost", field(cached, "lp_amount"));
                number(row, "tier", field(cached, "tier"));
                number(row, "consumptionRate", field(cached, "consumption"));
                number(row, "drainRate", field(cached, "drain"));
            }
            case "alchemy" -> {
                number(row, "lpCost", field(cached, "lp"));
                number(row, "orbLevel", call(source, "getOrbLevel"));
            }
            case "orb_shaped", "orb_shapeless" -> {
                Object cachedInputs = field(cached, "ingredients");
                grid(row, cachedInputs, "orb_shaped".equals(machine), 3, 25, 6);
                if (!(cachedInputs instanceof List<?> stacks)) return;
                // Native integer ingredients are minimum tiers, not the levels of the displayed orbs.
                nativeInputs(source).stream().filter(Integer.class::isInstance).mapToInt(Integer.class::cast)
                        .max().ifPresent(tier -> row.properties.addProperty("bloodOrbTier", tier));
                for (int slot = 0; slot < stacks.size(); slot++) {
                    if (stacks.get(slot) instanceof PositionedStack stack && reusableOrb(stack)) row.keepInput(slot);
                }
            }
            case "meteor" -> {
                number(row, "lpCost", call(cached, "getCost"));
                number(row, "radius", call(cached, "getRadius"));
                number(row, "fillerChancePercent", field(cached, "fillerChance"));
            }
            case "calcinator" -> number(row, "reagentAmount", call(cached, "getAmount"));
            default -> { }
        }
    }

    private static List<?> nativeInputs(Object source) throws ReflectiveOperationException {
        Object inputs = call(source, "getInput");
        if (inputs instanceof Object[] array) return Arrays.asList(array);
        return inputs instanceof List<?> list ? list : List.of();
    }

    private static boolean reusableOrb(PositionedStack stack) {
        ItemStack[] choices = stack.items == null || stack.items.length == 0 ? new ItemStack[]{stack.item} : stack.items;
        for (ItemStack choice : choices) {
            if (choice == null || choice.getItem() == null || !bloodBattery(choice.getItem().getClass())) return false;
            // EnergyBattery returns the orb as its own crafting container. Check on a detached stack.
            ItemStack copy = choice.copy();
            copy.stackSize = 1;
            if (!choice.getItem().hasContainerItem(copy.copy())
                    || !ItemStack.areItemStacksEqual(copy, choice.getItem().getContainerItem(copy.copy()))) return false;
        }
        return true;
    }

    private static boolean bloodBattery(Class<?> type) {
        for (; type != null; type = type.getSuperclass()) {
            if (type.getName().equals(MOD_PACKAGE + "common.items.EnergyBattery")) return true;
        }
        return false;
    }
}
