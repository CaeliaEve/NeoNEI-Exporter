package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.item.ItemFluidDisplay;
import codechicken.nei.recipe.ICraftingHandler;
import cpw.mods.fml.common.Loader;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTank;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.reflect.ReflectionFactory;

import java.awt.Rectangle;
import java.lang.reflect.Proxy;
import java.util.List;

import static com.neonei.exporter.capture.P1CaptureTest.positioned;
import static org.junit.jupiter.api.Assertions.*;

class P1BRecipeAdapterTest {
    @BeforeAll static void bootstrapVanillaRegistries() throws Exception {
        // Forge's fluid registry needs vanilla blocks and an inactive FML container. A plain JUnit
        // worker isn't a LaunchClassLoader, so only supply the inert Loader singleton it queries.
        var field = Loader.class.getDeclaredField("instance");
        field.setAccessible(true);
        if (field.get(null) == null) field.set(null, ReflectionFactory.getReflectionFactory()
                .newConstructorForSerialization(Loader.class, Object.class.getDeclaredConstructor()).newInstance());
        Bootstrap.func_151354_b();
    }

    @Test void matchesOnlyTheSupportedInstalledHandlers() {
        var forestry = ForestryRecipeAdapter.INSTANCE;
        var enderIo = EnderIoRecipeAdapter.INSTANCE;
        var botania = BotaniaRecipeAdapter.INSTANCE;
        var tconstruct = TConstructRecipeAdapter.INSTANCE;
        assertEquals(List.of("forestry", "enderio", "botania", "tconstruct"),
                List.of(forestry.name(), enderIo.name(), botania.name(), tconstruct.name()));
        for (String name : List.of("Bottler", "Fermenter", "Carpenter", "Squeezer", "Centrifuge", "Moistener", "Still", "Fabricator"))
            assertEquals(name, forestry.machine("forestry.factory.recipes.nei.NEIHandler" + name));
        for (String name : List.of("SagMill", "AlloySmelter", "SliceAndSplice", "SoulBinder", "Vat", "Enchanter"))
            assertEquals(name, enderIo.machine("crazypants.enderio.nei." + name + "RecipeHandler"));
        for (String name : List.of("ManaPool", "PetalApothecary", "RunicAltar", "ElvenTrade", "Brewery", "PureDaisy",
                "FloatingFlowers"))
            assertEquals(name, botania.machine("vazkii.botania.client.integration.nei.recipe.RecipeHandler" + name));
        for (String name : List.of("CastingTable", "CastingBasin", "Melting", "Alloying"))
            assertEquals(name, tconstruct.machine("tconstruct.plugins.nei.RecipeHandler" + name));
        assertNull(forestry.machine("other.forestry.factory.recipes.nei.NEIHandlerStill"));
        assertNull(enderIo.machine("crazypants.enderio.nei.SagMillRecipeHandler$MillRecipe"));
        assertNull(botania.machine("vazkii.botania.client.integration.nei.recipe.RecipeHandlerUnknown"));
        assertNull(tconstruct.machine("tconstruct.plugins.nei.RecipeHandlerDryingRack"));
    }

    public static final class PositionedTank {
        final Rectangle position;
        final FluidTank[] tanks;
        PositionedTank(int x, FluidStack... fluids) {
            position = new Rectangle(x, 4, 16, 58);
            tanks = java.util.Arrays.stream(fluids).map(fluid -> new FluidTank(fluid, 10000)).toArray(FluidTank[]::new);
        }
    }

    public static final class FermenterCache {
        final FluidStack input = new FluidStack(FluidRegistry.WATER, 200);
        final FluidStack output = new FluidStack(FluidRegistry.LAVA, 150);
        public List<PositionedTank> getFluidTanks() {
            return List.of(new PositionedTank(30, input), new PositionedTank(120, output));
        }
    }

    @Test void forestryReadsTankAmountsAndUsesOnlyCraftingGridInputs() throws Exception {
        var cache = new FermenterCache();
        RecipeRow row = new RecipeRow("fermenter", 0, "forestry");
        ForestryRecipeAdapter.INSTANCE.enrich("Fermenter", cache, null, row);
        assertEquals(200, row.properties.get("fermentationValue").getAsInt());
        var choice = row.json().getAsJsonArray("inputs").get(0).getAsJsonObject().getAsJsonArray("choices").get(0).getAsJsonObject();
        assertEquals("fluid:water", choice.get("key").getAsString());
        assertEquals(200, choice.get("amount").getAsInt());
        var output = row.json().getAsJsonArray("outputs").get(0).getAsJsonObject();
        assertEquals("fluid:lava", output.get("key").getAsString());
        assertEquals(150, output.get("amount").getAsInt());

        var alternatives = ForestryRecipeAdapter.tankFluids(new PositionedTank(117,
                cache.input, new FluidStack(FluidRegistry.WATER, 50), cache.input.copy()));
        assertEquals(List.of(200, 50), alternatives.stream().map(f -> f.amount).toList());
        alternatives.get(0).amount = 1;
        assertEquals(200, cache.input.amount);
        Item item = new Item();
        var inputs = List.of(positioned(item, 62, 6), positioned(item, 98, 42), positioned(item, 134, 6));
        assertArrayEquals(new Integer[]{0, null, null, null, null, null, null, null, 1},
                ForestryRecipeAdapter.gridSlots("Fabricator", inputs, 2));
        assertNull(ForestryRecipeAdapter.gridSlots("Fabricator", inputs, 3));
    }

    public static final class VatCache {
        private final int energy = 3600;
        private final FluidStack inFluid = new FluidStack(FluidRegistry.WATER, 1000);
        private final FluidStack result = new FluidStack(FluidRegistry.LAVA, 1000);
        public int getInputFluidAmount() { return 250; }
        public int getResultFluidAmount() { return 180; }
    }

    public static final class SagSource {
        enum Bonus { CHANCE_ONLY }
        public Bonus getBonusType() { return Bonus.CHANCE_ONLY; }
        public int getEnergyRequired() { return 1500; }
    }

    @Test void enderIoUsesVatQuantitiesAndSagMillOutputChances() throws Exception {
        var vatCache = new VatCache();
        RecipeRow vat = new RecipeRow("vat", 0, "enderio");
        var adapter = EnderIoRecipeAdapter.INSTANCE;
        adapter.enrich("Vat", vatCache, null, vat);
        assertEquals(3600, vat.properties.get("energyRf").getAsInt());
        assertEquals(250, vat.json().getAsJsonArray("inputs").get(0).getAsJsonObject().getAsJsonArray("choices")
                .get(0).getAsJsonObject().get("amount").getAsInt());
        assertEquals(180, vat.json().getAsJsonArray("outputs").get(0).getAsJsonObject().get("amount").getAsInt());
        assertEquals(1000, vatCache.inFluid.amount);
        assertEquals(1000, vatCache.result.amount);

        class SagCache {
            final int energy = 1500;
            final float[] outputChance = {1f, .375f};
        }
        assertTrue(adapter.otherStacksAreOutputs("SagMill"));
        assertFalse(adapter.otherStacksAreOutputs("AlloySmelter"));
        RecipeRow sag = new RecipeRow("sag", 0, "enderio");
        sag.output(0, "item", "test:primary@0", 1, 10000, "result");
        sag.output(1, "item", "test:secondary@0", 1, 10000, "result");
        adapter.enrich("SagMill", new SagCache(), new SagSource(), sag);
        assertEquals(1500, sag.properties.get("energyRf").getAsInt());
        assertEquals("CHANCE_ONLY", sag.properties.get("bonusType").getAsString());
        assertEquals(3750, sag.json().getAsJsonArray("outputs").get(1).getAsJsonObject().get("chance").getAsInt());
    }

    @Test void botaniaReadsBothManaFieldsAndCopiesTheCatalyst() throws Exception {
        ItemStack catalystStack = new ItemStack(new Item());
        class Cache {
            final int mana = 500, manaUsage = 1200;
            final PositionedStack catalyst = new PositionedStack(catalystStack, 21, 5, false);
        }
        Cache cache = new Cache();
        RecipeRow pool = new RecipeRow("pool", 0, "botania");
        BotaniaRecipeAdapter.enrich("ManaPool", cache, pool, copy -> {
            assertNotSame(cache.catalyst.item, copy);
            copy.stackSize = 12;
            return "Botania:alchemyCatalyst@0";
        });
        assertEquals(1, cache.catalyst.item.stackSize);
        assertEquals(500, pool.properties.get("mana").getAsInt());
        assertEquals("Botania:alchemyCatalyst@0", pool.properties.get("catalyst").getAsString());
        RecipeRow altar = new RecipeRow("altar", 0, "botania");
        BotaniaRecipeAdapter.INSTANCE.enrich("RunicAltar", cache, null, altar);
        assertEquals(1200, altar.properties.get("mana").getAsInt());
        assertFalse(altar.properties.has("catalyst"));
        RecipeRow brewery = new RecipeRow("brewery", 0, "botania");
        BotaniaRecipeAdapter.INSTANCE.enrich("Brewery", cache, null, brewery);
        assertEquals(500, brewery.properties.get("mana").getAsInt());
    }

    @Test void tconstructKeepsTankAmountsFromGenericProjectionAndAddsCastingAndMeltingData() throws Exception {
        var oldDisplay = ItemFluidDisplay.INSTANCE;
        try {
            new ItemFluidDisplay();
            var first = new PositionedStack.Tank(new FluidStack(FluidRegistry.WATER, 144), 21, 9, 18, 32, 500);
            var second = new PositionedStack.Tank(new FluidStack(FluidRegistry.LAVA, 72), 39, 9, 18, 32, 500);
            var result = new PositionedStack.Tank(new FluidStack(FluidRegistry.WATER, 216), 118, 9, 18, 32, 500);
            var handler = (ICraftingHandler) Proxy.newProxyInstance(ICraftingHandler.class.getClassLoader(),
                    new Class<?>[]{ICraftingHandler.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getIngredientStacks" -> List.of(first, second);
                        case "getResultStack" -> result;
                        case "getOtherStacks" -> List.of();
                        default -> throw new AssertionError(method);
                    });
            RecipeRow alloy = new RecipeRow("alloying", 0, "tconstruct");
            GenericNeiAdapter.project(handler, 0, alloy);
            var inputs = alloy.json().getAsJsonArray("inputs");
            for (int i = 0; i < 2; i++) {
                var input = inputs.get(i).getAsJsonObject();
                assertEquals("fluid", input.get("kind").getAsString());
                assertEquals(i == 0 ? 144 : 72, input.getAsJsonArray("choices").get(0).getAsJsonObject().get("amount").getAsInt());
            }
            assertEquals(216, alloy.json().getAsJsonArray("outputs").get(0).getAsJsonObject().get("amount").getAsInt());
        } finally {
            ItemFluidDisplay.INSTANCE = oldDisplay;
        }
        class MeltingCache { private final int temperature = 850; }
        class CastingSource { private final boolean consumeCast = false; }
        RecipeRow melting = new RecipeRow("melting", 0, "tconstruct"), casting = new RecipeRow("casting", 0, "tconstruct");
        TConstructRecipeAdapter.INSTANCE.enrich("Melting", new MeltingCache(), null, melting);
        TConstructRecipeAdapter.INSTANCE.enrich("CastingTable", new Object(), new CastingSource(), casting);
        assertEquals(850, melting.properties.get("temperature").getAsInt());
        assertFalse(casting.properties.get("consumeCast").getAsBoolean());
    }
}
