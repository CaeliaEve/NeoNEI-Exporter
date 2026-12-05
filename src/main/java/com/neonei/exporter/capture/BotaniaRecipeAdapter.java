package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

final class BotaniaRecipeAdapter extends NeiRecipeEnrichment {
    static final BotaniaRecipeAdapter INSTANCE = new BotaniaRecipeAdapter();
    private static final String FLOATING_FLOWERS = "FloatingFlowers";
    private static final Set<String> MACHINES = Set.of(
            "ManaPool", "PetalApothecary", "RunicAltar", "ElvenTrade", "Brewery", "PureDaisy", FLOATING_FLOWERS);

    @Override public String name() { return "botania"; }
    @Override String machine(String className) {
        return match(className, "vazkii.botania.client.integration.nei.recipe.RecipeHandler", MACHINES);
    }

    @Override public void collect(ICraftingHandler handler, RecipeEmitContext emit) throws Exception {
        if (!FLOATING_FLOWERS.equals(machine(handler.getClass().getName()))) {
            super.collect(handler, emit);
            return;
        }
        List<ItemStack> targets = emit.snapshot(rows -> {
            List<ItemStack> stacks = new ArrayList<>();
            if (staticField(handler, "vazkii.botania.common.block.ModBlocks", "floatingSpecialFlower")
                    instanceof Block block) {
                Item item = Item.getItemFromBlock(block);
                if (item != null) item.getSubItems(item, null, stacks);
            }
            stacks.removeIf(stack -> stack == null);
            return stacks;
        });
        emit.emitItemQueries(handler, targets, (loaded, index, row, rows) -> {
            GenericNeiAdapter.project(loaded, index, row);
            Integer[] cells = new Integer[9];
            int cell = 0;
            for (var ingredient : row.json().getAsJsonArray("inputs")) {
                if (cell >= cells.length) break;
                cells[cell++] = ingredient.getAsJsonObject().get("slot").getAsInt();
            }
            row.grid(false, cells);
            row.properties.addProperty("type", "floating_flower");
        }, row -> {
            var outputs = row.json().getAsJsonArray("outputs");
            return outputs.size() > 0 ? outputs.get(0).getAsJsonObject().get("key").getAsString()
                    : row.json().toString();
        });
    }

    @Override void enrich(String machine, Object cached, Object source, RecipeRow row) throws ReflectiveOperationException {
        enrich(machine, cached, row, stack -> StackSerializer.item(stack).key());
    }

    static void enrich(String machine, Object cached, RecipeRow row, Function<ItemStack, String> itemKey)
            throws ReflectiveOperationException {
        switch (machine) {
            case "ManaPool", "Brewery" -> number(row, "mana", field(cached, "mana"));
            case "RunicAltar" -> number(row, "mana", field(cached, "manaUsage"));
            default -> { }
        }
        if ("ManaPool".equals(machine) && field(cached, "catalyst") instanceof PositionedStack catalyst
                && catalyst.item != null)
            row.properties.addProperty("catalyst", itemKey.apply(catalyst.item.copy()));
    }
}
