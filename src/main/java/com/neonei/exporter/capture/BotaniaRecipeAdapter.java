package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import net.minecraft.item.ItemStack;

import java.util.Set;
import java.util.function.Function;

final class BotaniaRecipeAdapter extends NeiRecipeEnrichment {
    static final BotaniaRecipeAdapter INSTANCE = new BotaniaRecipeAdapter();
    private static final Set<String> MACHINES = Set.of(
            "ManaPool", "PetalApothecary", "RunicAltar", "ElvenTrade", "Brewery", "PureDaisy");

    @Override public String name() { return "botania"; }
    @Override String machine(String className) {
        return match(className, "vazkii.botania.client.integration.nei.recipe.RecipeHandler", MACHINES);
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
