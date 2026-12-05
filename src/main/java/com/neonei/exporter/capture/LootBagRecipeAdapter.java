package com.neonei.exporter.capture;

import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.TemplateRecipeHandler;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.item.ItemStack;

import java.util.List;

import static com.neonei.exporter.capture.CaptureRows.object;

final class LootBagRecipeAdapter extends NeiRecipeEnrichment {
    static final LootBagRecipeAdapter INSTANCE = new LootBagRecipeAdapter();

    @Override public String name() { return "lootbags"; }

    @Override String machine(String className) {
        return "eu.usrv.enhancedlootbags.integration.nei.LootBagRecipeHandler".equals(className) ? "lootbag" : null;
    }

    @Override void project(String machine, ICraftingHandler handler, int index, RecipeRow row, CaptureRows rows)
            throws Exception {
        Object cached = ((TemplateRecipeHandler) handler).arecipes.get(index);
        if (!projectDrops(cached, row, rows, categoryId(handler), index)) {
            GenericNeiAdapter.project(handler, index, row, handler.getIngredientStacks(index), stack -> true, true);
        }
    }

    static boolean projectDrops(Object cached, RecipeRow row, CaptureRows rows, String category, int index)
            throws Exception {
        Object group = field(cached, "lootGroup");
        if (!(call(group, "getDrops") instanceof List<?> drops)
                || !(field(cached, "input") instanceof List<?> inputs)) return false;

        // NEI cycles grouped drops in the same output slot. Project the full configured drop table.
        GenericNeiAdapter.projectInputs(row, 0, inputs, stack -> true);
        int maxWeight = ((Number) call(group, "getMaxWeight")).intValue();
        Object rarity = call(group, "getGroupRarity");
        JsonArray projected = new JsonArray();
        JsonObject properties = object("groupId", call(group, "getGroupID"), "groupName", call(group, "getGroupName"),
                "rarity", rarity instanceof Enum<?> value ? value.name() : null,
                "minItems", call(group, "getMinItems"), "maxItems", call(group, "getMaxItems"), "maxWeight", maxWeight,
                "combineWithTrash", call(group, "getCombineWithTrash"), "trashGroup", call(group, "getTrashGroup"),
                "drops", projected);
        for (var property : properties.entrySet()) row.properties.add(property.getKey(), property.getValue());
        for (int slot = 0; slot < drops.size(); slot++) {
            int outputSlot = slot;
            JsonObject drop = rows.attempt("recipes", category, index, "lootbag_drop",
                    () -> projectDrop(row, drops.get(outputSlot), maxWeight, outputSlot), null);
            if (drop != null) projected.add(drop);
        }
        return true;
    }

    private static JsonObject projectDrop(RecipeRow row, Object drop, int maxWeight, int slot)
            throws ReflectiveOperationException {
        int amount = ((Number) call(drop, "getAmount")).intValue();
        int weight = ((Number) call(drop, "getChance")).intValue();
        Integer chance = chanceBps(weight, maxWeight);
        Object stack = call(drop, "getItemStack");
        String item = stack instanceof ItemStack source ? StackSerializer.item(source.copy()).key() : null;
        JsonObject data = object("id", call(drop, "getIdentifier"), "item", item, "amount", amount,
                "weight", weight, "chanceBps", chance, "isRandomAmount", call(drop, "getIsRandomAmount"),
                "limitedDropCount", call(drop, "getLimitedDropCount"), "itemGroup", call(drop, "getItemDropGroup"));
        if (item != null) row.output(slot, "item", item, amount, chance == null ? 0 : chance, "result");
        return data;
    }

    static Integer chanceBps(int weight, int maxWeight) {
        return maxWeight <= 0 ? null : (int) Math.max(1, Math.min(10000, Math.round(weight * 10000.0 / maxWeight)));
    }
}
