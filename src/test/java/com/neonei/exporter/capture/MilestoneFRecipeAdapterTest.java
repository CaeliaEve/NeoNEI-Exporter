package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTank;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static com.neonei.exporter.capture.P1CaptureTest.positioned;
import static org.junit.jupiter.api.Assertions.*;

class MilestoneFRecipeAdapterTest {
    @BeforeAll static void bootstrap() throws Exception {
        P1BRecipeAdapterTest.bootstrapVanillaRegistries();
    }

    @Test void ae2FacadeProjectsAShapedGridWithHoles() throws Exception {
        var adapter = Ae2RecipeAdapter.INSTANCE;
        String machine = adapter.machine("appeng.integration.modules.NEIHelpers.NEIFacadeRecipeHandler");
        assertEquals("facade", machine);
        record Cache(List<PositionedStack> ingredients) {}
        var ingredients = List.of(positioned(Items.stick, 43, 6), positioned(Items.coal, 43, 24),
                positioned(Items.stick, 43, 42));
        RecipeRow row = new RecipeRow("facade", 0, adapter.name());
        adapter.project(machine, handler(ingredients, positioned(Items.diamond, 0, 0), List.of()), 0, row);
        adapter.enrich(machine, new Cache(ingredients), null, row);
        assertEquals("facade", row.properties.get("machine").getAsString());
        assertEquals(new JsonParser().parse("""
                {"width":3,"height":3,"shaped":true,"cells":[null,0,null,null,1,null,null,2,null]}
                """), row.json().get("grid"));
        assertEquals(3, row.json().getAsJsonArray("inputs").size());
    }

    @Test void binnieUsesTankPositionAndIdentityAndReadsGeneticsProperties() throws Exception {
        var adapter = BinnieRecipeAdapter.INSTANCE;
        for (String name : List.of("Incubator", "Genepool", "Analyzer", "Isolator", "Acclimatiser", "Inoculator", "Splicer"))
            assertEquals(name.toLowerCase(Locale.ROOT), adapter.machine("binnie.genetics.nei." + name + "RecipeHandler"));
        assertNull(adapter.machine("binnie.genetics.nei.IncubatorRecipeHandler$CachedIncubatorRecipe"));

        var water = new FluidStack(FluidRegistry.WATER, 120);
        var lava = new FluidStack(FluidRegistry.LAVA, 40);
        var left = new Tank(new Rectangle(82, 0, 1, 1), new FluidTank[]{tank(water), tank(lava), null}, null);
        var right = new Tank(new Rectangle(83, 0, 1, 1), new FluidTank[]{tank(lava), tank(lava.copy())}, null);
        var fallback = new Tank(new Rectangle(84, 0, 1, 1), new FluidTank[]{null}, tank(water));
        class Incubator {
            private final String lossChance = "15%", tickChance = "4%";
            public List<Tank> getFluidTanks() { return Arrays.asList(left, right, fallback, null); }
            public Tank getFluidTank() { return right; }
        }
        RecipeRow incubator = new RecipeRow("genetics", 0, adapter.name());
        adapter.enrich("incubator", new Incubator(), null, incubator);
        assertEquals(CaptureRows.object("machine", "incubator", "lossChance", "15%", "tickChance", "4%"),
                incubator.properties);
        var inputs = incubator.json().getAsJsonArray("inputs");
        assertEquals(1, inputs.size());
        var choices = inputs.get(0).getAsJsonObject().getAsJsonArray("choices");
        assertEquals(2, choices.size());
        assertEquals("fluid:water", choices.get(0).getAsJsonObject().get("key").getAsString());
        assertEquals(120, choices.get(0).getAsJsonObject().get("amount").getAsInt());
        assertEquals("fluid:lava", choices.get(1).getAsJsonObject().get("key").getAsString());
        assertEquals(2, incubator.json().getAsJsonArray("outputs").size());
        assertEquals("fluid:lava", output(incubator, 0).get("key").getAsString());
        assertEquals(40, output(incubator, 0).get("amount").getAsInt());
        assertEquals("fluid:water", output(incubator, 1).get("key").getAsString());

        var acclimatiser = new RecipeRow("genetics", 1, adapter.name());
        record Acclimatiser(float effect, Tolerance type) {
            public Tank getFluidTank() { return leftTank(); }
            private static Tank leftTank() {
                return new Tank(new Rectangle(25, 0, 1, 1), null, tank(new FluidStack(FluidRegistry.WATER, 10)));
            }
        }
        adapter.enrich("acclimatiser", new Acclimatiser(.5f, Tolerance.HUMIDITY), null, acclimatiser);
        assertEquals(.5f, acclimatiser.properties.get("effect").getAsFloat());
        assertEquals("humidity", acclimatiser.properties.get("toleranceType").getAsString());
        assertEquals(1, acclimatiser.json().getAsJsonArray("inputs").size());
        assertEquals(120, water.amount);
    }

    @Test void binnieLumbermillProjectsEveryResultInBothCacheLayouts() throws Exception {
        var adapter = BinnieRecipeAdapter.INSTANCE;
        String machine = adapter.machine("binnie.extratrees.nei.NEIHandlerLumbermill");
        assertEquals("lumbermill", machine);
        var plank = positioned(Items.stick, 0, 0);
        var bark = positioned(Items.paper, 0, 0);
        var sawdust = positioned(Items.sugar, 0, 0);
        var input = List.of(positioned(Items.coal, 0, 0));
        for (ICraftingHandler nei : List.of(handler(input, plank, List.of(bark, sawdust)),
                handler(input, null, List.of(plank, bark, sawdust)))) {
            RecipeRow row = new RecipeRow(machine, 0, adapter.name());
            adapter.project(machine, nei, 0, row);
            assertEquals(1, row.json().getAsJsonArray("inputs").size());
            assertEquals(3, row.json().getAsJsonArray("outputs").size());
            assertEquals("minecraft:stick@0", output(row, 0).get("key").getAsString());
            assertEquals("minecraft:paper@0", output(row, 1).get("key").getAsString());
            assertEquals("minecraft:sugar@0", output(row, 2).get("key").getAsString());
        }
    }

    @Test void ic2ClampsScrapboxChancesAndKeepsCannerAmounts() throws Exception {
        var adapter = Ic2RecipeAdapter.INSTANCE;
        String prefix = "ic2.neiIntegration.core.recipehandler.";
        assertEquals("scrapbox", adapter.machine(prefix + "ScrapboxRecipeHandler"));
        assertEquals("fluid_canner", adapter.machine(prefix + "FluidCannerRecipeHandler"));
        assertEquals("solid_canner", adapter.machine(prefix + "SolidCannerRecipeHandler"));
        record Scrapbox(float chance) {}
        float[] fractions = {.125f, .000001f, 2f, Float.NaN, 0f};
        int[] expected = {1250, 1, 10000, 10000, 10000};
        for (int i = 0; i < fractions.length; i++) {
            RecipeRow row = new RecipeRow("scrapbox", i, adapter.name());
            row.output(0, "item", "minecraft:coal@0", 1, 10000, "result");
            row.output(1, "item", "minecraft:stick@0", 1, 10000, "result");
            adapter.enrich("scrapbox", new Scrapbox(fractions[i]), null, row);
            assertEquals(expected[i], output(row, 0).get("chance").getAsInt());
            assertEquals(10000, output(row, 1).get("chance").getAsInt());
        }
        record Canner(FluidStack fluidInput, FluidStack fluidOutput) {}
        var cached = new Canner(new FluidStack(FluidRegistry.WATER, 500), new FluidStack(FluidRegistry.LAVA, 250));
        RecipeRow row = new RecipeRow("canner", 0, adapter.name());
        adapter.enrich("fluid_canner", cached, null, row);
        var choice = row.json().getAsJsonArray("inputs").get(0).getAsJsonObject().getAsJsonArray("choices")
                .get(0).getAsJsonObject();
        assertEquals("fluid:water", choice.get("key").getAsString());
        assertEquals(500, choice.get("amount").getAsInt());
        assertEquals("fluid:lava", output(row, 0).get("key").getAsString());
        assertEquals(250, output(row, 0).get("amount").getAsInt());
        RecipeRow empty = new RecipeRow("canner", 1, adapter.name());
        adapter.enrich("fluid_canner", new Canner(null, new FluidStack(FluidRegistry.WATER, 0)), null, empty);
        assertEquals(0, empty.json().getAsJsonArray("inputs").size());
        assertEquals(0, empty.json().getAsJsonArray("outputs").size());
    }

    @Test void thaumcraftAddonsUseExistingArcaneAndInfusionProjection() throws Exception {
        var adapter = TcRecipeAdapter.INSTANCE;
        String salis = "dev.rndmorris.salisarcana.common.compat.nei.Wand";
        for (String part : List.of("Core", "Cap")) {
            String type = TcRecipeAdapter.type(salis + part + "SubstitutionHandler");
            assertEquals("arcane_shapeless", type);
            var row = new RecipeRow("wand", 0, adapter.name());
            adapter.project(type, handler(List.of(positioned(Items.coal, 75, 65)), null, List.of()), 0, row);
            assertEquals(new JsonParser().parse("""
                    {"width":3,"height":3,"shaped":false,"cells":[null,null,null,null,0,null,null,null,null]}
                    """), row.json().get("grid"));
        }
        assertEquals("infusion", TcRecipeAdapter.type("thaumic.tinkerer.client.nei.NEINecromancyHandler"));
    }

    @Test void infusedSeedMatchesDropsBySlotAndKeyWithoutOverwritingDuplicates() throws Exception {
        var adapter = TcRecipeAdapter.INSTANCE;
        String type = TcRecipeAdapter.type("thaumic.tinkerer.client.nei.NEIInfusedSeedRecipeHandler");
        assertEquals("infused_seed", type);
        var iron = positioned(Items.iron_ingot, 0, 0);
        var diamond = positioned(Items.diamond, 0, 0);
        var nei = handler(List.of(positioned(Items.wheat_seeds, 0, 0)), null, List.of(diamond, iron, iron));
        RecipeRow row = new RecipeRow("seed", 0, adapter.name());
        adapter.project(type, nei, 0, row);
        record Drop(ItemStack stack, float chance) {}
        record Wrapper(List<Drop> drops) {}
        record Seed(Wrapper wrapper) {}
        adapter.enrich(type, new Seed(new Wrapper(List.of(new Drop(iron.item, 25f), new Drop(diamond.item, .5f),
                new Drop(iron.item, .000001f)))), null, row);
        assertEquals(1, row.json().getAsJsonArray("inputs").size());
        assertEquals(3, row.json().getAsJsonArray("outputs").size());
        assertEquals(5000, output(row, 0).get("chance").getAsInt());
        assertEquals(2500, output(row, 1).get("chance").getAsInt());
        assertEquals(1, output(row, 2).get("chance").getAsInt());
    }

    @Test void infernalBlastfurnaceKeepsBonusWithOrWithoutSourceMetadata() throws Exception {
        var adapter = TcRecipeAdapter.INSTANCE;
        String type = TcRecipeAdapter.type("witchinggadgets.client.nei.NEIInfernalBlastfurnaceHandler");
        assertEquals("infernal_blastfurnace", type);
        class Source {
            public long getSmeltingTime() { return 240L; }
            public boolean isSpecial() { return true; }
        }
        var nei = handler(List.of(positioned(Items.coal, 0, 0)), positioned(Items.iron_ingot, 0, 0),
                List.of(positioned(Items.gold_nugget, 0, 0)));
        for (Object source : Arrays.asList(new Source(), null)) {
            RecipeRow row = new RecipeRow("infernal", 0, adapter.name());
            adapter.project(type, nei, 0, row);
            adapter.enrich(type, new Object(), source, row);
            assertEquals(1, row.json().getAsJsonArray("inputs").size());
            assertEquals("result", output(row, 0).get("role").getAsString());
            assertEquals("bonus", output(row, 1).get("role").getAsString());
            if (source == null) {
                assertFalse(row.properties.has("special"));
                assertTrue(row.json().get("durationTicks").isJsonNull());
            } else {
                assertTrue(row.properties.get("special").getAsBoolean());
                assertEquals(240L, row.json().get("durationTicks").getAsLong());
            }
        }
    }

    private enum Tolerance { HUMIDITY }
    private record Tank(Rectangle position, FluidTank[] tanks, FluidTank tank) {}
    private static FluidTank tank(FluidStack fluid) { return new FluidTank(fluid, 1000); }

    private static JsonObject output(RecipeRow row, int index) {
        return row.json().getAsJsonArray("outputs").get(index).getAsJsonObject();
    }

    private static ICraftingHandler handler(List<PositionedStack> inputs, PositionedStack result,
                                            List<PositionedStack> others) {
        return (ICraftingHandler) Proxy.newProxyInstance(ICraftingHandler.class.getClassLoader(),
                new Class<?>[]{ICraftingHandler.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getIngredientStacks" -> inputs;
                    case "getResultStack" -> result;
                    case "getOtherStacks" -> others;
                    case "getAuxiliaryStacks" -> List.of();
                    default -> throw new AssertionError(method);
                });
    }
}
