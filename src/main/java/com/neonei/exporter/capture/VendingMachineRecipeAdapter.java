package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.TemplateRecipeHandler;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.neonei.exporter.io.TypedNbt;
import net.minecraft.nbt.NBTTagCompound;

import java.util.List;

import static com.neonei.exporter.capture.CaptureRows.object;

final class VendingMachineRecipeAdapter extends NeiRecipeEnrichment {
    static final VendingMachineRecipeAdapter INSTANCE = new VendingMachineRecipeAdapter();

    @Override public String name() { return "vendingmachine"; }
    @Override String machine(String className) {
        return "com.cubefury.vendingmachine.integration.nei.NeiRecipeHandler".equals(className) ? "trade" : null;
    }

    @Override void project(String machine, ICraftingHandler handler, int index, RecipeRow row, CaptureRows rows)
            throws Exception {
        projectTrade(((TemplateRecipeHandler) handler).arecipes.get(index), row, rows, categoryId(handler), index);
    }

    static void projectTrade(Object cached, RecipeRow row, CaptureRows rows, String category, int index)
            throws Exception {
        int kept = GenericNeiAdapter.projectInputs(row, 0, (List<?>) field(cached, "inputs"), stack -> true);
        int end = GenericNeiAdapter.projectInputs(row, kept, (List<?>) field(cached, "ncInputs"), stack -> true);
        for (int slot = kept; slot < end; slot++) row.keepInput(slot);
        if (field(cached, "outputs") instanceof List<?> outputs) {
            for (int slot = 0; slot < outputs.size(); slot++)
                if (outputs.get(slot) instanceof PositionedStack stack) GenericNeiAdapter.positionedOutput(row, slot, stack);
        }
        JsonArray conditions = new JsonArray();
        if (field(cached, "requirements") instanceof List<?> requirements) for (Object condition : requirements) {
            if (condition == null) continue;
            JsonElement nbt = rows.attempt("recipes", category, index, "vending_condition", () -> {
                NBTTagCompound tag = new NBTTagCompound();
                Object result = call(condition, "writeToNBT", NBTTagCompound.class, tag);
                return TypedNbt.encode(result instanceof NBTTagCompound compound ? compound : tag);
            }, null);
            conditions.add(object("class", condition.getClass().getName(), "nbt", nbt));
        }
        row.properties.add("conditions", conditions);
    }
}
