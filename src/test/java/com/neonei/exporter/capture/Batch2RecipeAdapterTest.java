package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.FuelRecipeHandler;
import codechicken.nei.recipe.FurnaceRecipeHandler;
import codechicken.nei.recipe.ShapedRecipeHandler;
import codechicken.nei.recipe.ShapelessRecipeHandler;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTank;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.reflect.ReflectionFactory;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.neonei.exporter.capture.P1CaptureTest.positioned;
import static org.junit.jupiter.api.Assertions.*;

class Batch2RecipeAdapterTest {
    @BeforeAll static void bootstrap() throws Exception {
        P1BRecipeAdapterTest.bootstrapVanillaRegistries();
    }

    @Test void avaritiaSerializesBothNineByNineLayoutsWithInputSlotIndices() throws Exception {
        var adapter = AvaritiaRecipeAdapter.INSTANCE;
        String prefix = "fox.spiteful.avaritia.compat.nei.Extreme";
        assertEquals("Shaped", adapter.machine(prefix + "ShapedRecipeHandler"));
        assertEquals("Shapeless", adapter.machine(prefix + "ShapelessRecipeHandler"));
        assertNull(adapter.machine(prefix + "ShapedRecipeHandler$CachedExtremeRecipe"));

        // Shaped cache slots are constructed column first, but grid cells are row major.
        var input = List.of(positioned(Items.stick, 3, 147), positioned(Items.coal, 147, 3),
                positioned(Items.diamond, 147, 147));
        RecipeRow shaped = project("avaritia", input);
        adapter.enrich("Shaped", new Ingredients(input), null, shaped);
        JsonObject wire = new JsonParser().parse(shaped.json().toString()).getAsJsonObject();
        JsonObject grid = wire.getAsJsonObject("grid");
        JsonArray cells = grid.getAsJsonArray("cells");
        assertEquals(9, grid.get("width").getAsInt());
        assertEquals(9, grid.get("height").getAsInt());
        assertTrue(grid.get("shaped").getAsBoolean());
        assertEquals(81, cells.size());
        assertTrue(cells.get(0).isJsonNull());
        assertEquals(0, cells.get(72).getAsInt());
        assertEquals(1, cells.get(8).getAsInt());
        assertEquals(2, cells.get(80).getAsInt());
        assertEquals("minecraft:coal@0", choice(shaped, cells.get(8).getAsInt()).get("key").getAsString());
        assertEquals(1, wire.getAsJsonArray("outputs").size());

        var full = new ArrayList<PositionedStack>();
        for (int i = 0; i < 81; i++) full.add(positioned(Items.coal, 3 + 18 * (i % 9), 3 + 18 * (i / 9)));
        RecipeRow shapeless = project("avaritia", full);
        adapter.enrich("Shapeless", new Ingredients(full), null, shapeless);
        assertFalse(shapeless.json().getAsJsonObject("grid").get("shaped").getAsBoolean());
        for (int i = 0; i < 81; i++) assertEquals(i, cells(shapeless).get(i).getAsInt());

        assertNull(RecipeGrid.slots(List.of(input.get(0), input.get(0)), 9, 9, 3, 3, 18, 18));
        assertNull(RecipeGrid.slots(List.of(positioned(Items.coal, 165, 3)), 9, 9, 3, 3, 18, 18));
        assertArrayEquals(new Integer[]{null, 0, 1, null}, RecipeGrid.slots(
                List.of(positioned(Items.coal, 21, 3), positioned(Items.coal, 3, 21)), 2, 2, 3, 3, 18, 18));
        assertThrows(IllegalArgumentException.class, () -> shaped.grid(9, 9, true, new Integer[9]));

        RecipeRow unfamiliar = project("avaritia", input);
        adapter.enrich("Shaped", new Object(), null, unfamiliar);
        assertTrue(unfamiliar.json().get("grid").isJsonNull());
        assertEquals(shaped.json().get("inputs"), unfamiliar.json().get("inputs"));
        assertEquals(shaped.json().get("outputs"), unfamiliar.json().get("outputs"));
    }

    @Test void bloodMagicReadsAltarAlchemyAndNativeOrbRequirements() throws Exception {
        var adapter = BloodMagicRecipeAdapter.INSTANCE;
        String prefix = "WayofTime.alchemicalWizardry.client.nei.NEI";
        List<String> names = List.of("AltarRecipeHandler", "AlchemyRecipeHandler", "BloodOrbShapedHandler",
                "BloodOrbShapelessHandler", "BindingRitualHandler", "MeteorRecipeHandler", "CalcinatorHandler");
        assertEquals(List.of("altar", "alchemy", "orb_shaped", "orb_shapeless", "binding", "meteor", "calcinator"),
                names.stream().map(name -> adapter.machine(prefix + name)).toList());
        assertNull(adapter.machine(prefix + "WrongRecipeHandler"));
        RecipeRow altar = new RecipeRow("altar", 0, "bloodmagic");
        record AltarCache(int lp_amount, int tier, int consumption, int drain) {}
        adapter.enrich("altar", new AltarCache(5000, 4, 20, 10), null, altar);
        assertEquals(CaptureRows.object("type", "altar", "lpCost", 5000, "tier", 4, "consumptionRate", 20,
                "drainRate", 10), altar.properties);

        class AlchemySource { public int getOrbLevel() { return 3; } }
        record AlchemyCache(int lp) {}
        RecipeRow alchemy = new RecipeRow("alchemy", 0, "bloodmagic");
        adapter.enrich("alchemy", new AlchemyCache(1700), new AlchemySource(), alchemy);
        assertEquals(CaptureRows.object("type", "alchemy", "lpCost", 1700, "orbLevel", 3), alchemy.properties);

        var input = List.of(positioned(Items.stick, 43, 24), positioned(Items.diamond, 61, 6));
        class OrbSource { public Object[] getInput() { return new Object[]{null, 2, List.of(new ItemStack(Items.stick))}; } }
        for (String machine : List.of("orb_shaped", "orb_shapeless")) {
            RecipeRow orb = project("bloodmagic", input);
            adapter.enrich(machine, new Ingredients(input), new OrbSource(), orb);
            assertEquals(machine, orb.properties.get("type").getAsString());
            assertEquals(2, orb.properties.get("bloodOrbTier").getAsInt());
            assertEquals(0, cells(orb).get(4).getAsInt());
            assertEquals(1, cells(orb).get(2).getAsInt());
            assertEquals("consume", choice(orb, 0).get("consume").getAsString());
        }
    }

    @Test void railcraftReadsCookTimeTankOutputRollingGridsAndCrusherChances() throws Exception {
        var adapter = RailcraftRecipeAdapter.INSTANCE;
        for (String machine : List.of("CokeOven", "BlastFurnace", "RollingMachineShaped", "RollingMachineShapeless",
                "RockCrusher"))
            assertEquals(machine, adapter.machine("tonius.neiintegration.mods.railcraft.RecipeHandler" + machine));
        assertNull(adapter.machine("tonius.neiintegration.mods.railcraft.RecipeHandlerRollingMachine"));
        FluidStack creosote = new FluidStack(FluidRegistry.WATER, 274);
        record CokeCache(int cookTime, Tank fluidOutput) {}
        var coke = project("railcraft", List.of(positioned(Items.coal, 21, 32)));
        adapter.enrich("CokeOven", new CokeCache(1800, new Tank(95, 13, creosote)), null, coke);
        assertEquals(1800, coke.json().get("durationTicks").getAsInt());
        assertFluid(output(coke, 1), 274);
        assertEquals(274, creosote.amount);

        record BlastCache(int cookTime) {}
        var blast = new RecipeRow("blast", 0, "railcraft");
        adapter.enrich("BlastFurnace", new BlastCache(1200), null, blast);
        assertEquals(1200, blast.json().get("durationTicks").getAsInt());

        record RollingCache(List<PositionedStack> inputs) {}
        for (boolean shaped : List.of(true, false)) {
            int top = shaped ? 8 : 6;
            var inputs = List.of(positioned(Items.iron_ingot, 25, top), positioned(Items.stick, 61, top + 36));
            var rolling = project("railcraft", inputs);
            adapter.enrich(shaped ? "RollingMachineShaped" : "RollingMachineShapeless",
                    new RollingCache(inputs), null, rolling);
            assertEquals(shaped, rolling.json().getAsJsonObject("grid").get("shaped").getAsBoolean());
            assertEquals(1, cells(rolling).get(8).getAsInt());
        }

        record CrusherCache(List<PositionedStack> outputs) {}
        class CrusherSource {
            public List<?> getOutputs() { return List.of(Map.entry(new ItemStack(Items.diamond), 0.0125f)); }
        }
        var crusher = project("railcraft", List.of(positioned(Items.coal, 12, 10)));
        adapter.enrich("RockCrusher", new CrusherCache(List.of(positioned(Items.diamond, 102, 10))),
                new CrusherSource(), crusher);
        assertEquals(125, output(crusher, 0).get("chance").getAsInt());
    }

    @Test void buildCraftReadsRfAndUsesTheMiddleRefineryTankAsOutput() throws Exception {
        var adapter = BuildCraftRecipeAdapter.INSTANCE;
        record Cache(int energy, long time, List<Tank> tanks) {}
        for (String machine : List.of("AssemblyTable", "IntegrationTable", "Refinery")) {
            assertEquals(machine, adapter.machine("buildcraft.compat.nei.RecipeHandler" + machine));
        }
        assertNull(adapter.machine("buildcraft.compat.nei.RecipeHandlerBase"));
        for (String machine : List.of("AssemblyTable", "IntegrationTable")) {
            RecipeRow row = new RecipeRow(machine, 0, "buildcraft");
            adapter.enrich(machine, new Cache(7200, 17, List.of()), null, row);
            assertEquals(7200, row.properties.get("energyRf").getAsInt());
            assertTrue(row.json().get("durationTicks").isJsonNull());
        }

        RecipeRow refinery = new RecipeRow("refinery", 0, "buildcraft");
        var first = new FluidStack(FluidRegistry.WATER, 160);
        var second = new FluidStack(FluidRegistry.LAVA, 25);
        var result = new FluidStack(FluidRegistry.WATER, 145);
        adapter.enrich("Refinery", new Cache(640, 28, List.of(
                new Tank(33, 23, first), new Tank(77, 23, result), new Tank(121, 23, second))), null, refinery);
        assertEquals(640, refinery.properties.get("energyRf").getAsInt());
        assertEquals(28, refinery.json().get("durationTicks").getAsInt());
        assertEquals("fluid:water", choice(refinery, 0).get("key").getAsString());
        assertEquals(160, choice(refinery, 0).get("amount").getAsInt());
        assertEquals("fluid:lava", choice(refinery, 1).get("key").getAsString());
        assertEquals(25, choice(refinery, 1).get("amount").getAsInt());
        assertFluid(output(refinery, 0), 145);
    }

    @Test void ae2KeepsOnlyOptionalInscriptionPlatesIncludingWhenTopIsAbsent() throws Exception {
        var adapter = Ae2RecipeAdapter.INSTANCE;
        String prefix = "appeng.integration.modules.NEIHelpers.NEI";
        assertEquals("shaped", adapter.machine(prefix + "AEShapedRecipeHandler"));
        assertEquals("shaped", adapter.machine(
                "net.p455w0rd.wirelesscraftingterminal.integration.modules.NEIHelpers.NEIAEShapedRecipeHandler"));
        assertEquals("shapeless", adapter.machine(prefix + "AEShapelessRecipeHandler"));
        assertEquals("inscriber", adapter.machine(prefix + "InscriberRecipeHandler"));
        assertNull(adapter.machine(prefix + "UnknownRecipeHandler"));
        var crafting = List.of(positioned(Items.coal, 61, 42), positioned(Items.diamond, 25, 6));
        for (String machine : List.of("shaped", "shapeless")) {
            RecipeRow row = project("ae2", crafting);
            adapter.enrich(machine, new Ingredients(crafting), null, row);
            assertEquals("shaped".equals(machine), row.json().getAsJsonObject("grid").get("shaped").getAsBoolean());
            assertEquals(0, cells(row).get(8).getAsInt());
            assertEquals(1, cells(row).get(0).getAsInt());
        }

        var top = positioned(Items.iron_ingot, 40, 5);
        var bottom = positioned(Items.gold_ingot, 40, 51);
        var middle = positioned(Items.diamond, 58, 28);
        var all = List.of(top, middle, bottom);
        RecipeRow inscribe = project("ae2", all);
        adapter.enrich("inscriber", new Ingredients(all), new Inscription(Process.Inscribe), inscribe);
        assertEquals("inscribe", inscribe.properties.get("processType").getAsString());
        assertEquals(List.of("keep", "consume", "keep"), consumes(inscribe, 3));
        RecipeRow press = project("ae2", all);
        adapter.enrich("inscriber", new Ingredients(all), new Inscription(Process.Press), press);
        assertEquals("press", press.properties.get("processType").getAsString());
        assertEquals(List.of("consume", "consume", "consume"), consumes(press, 3));
        var onlyBottom = List.of(middle, bottom);
        RecipeRow single = project("ae2", onlyBottom);
        adapter.enrich("inscriber", new Ingredients(onlyBottom), new Inscription(Process.Inscribe), single);
        assertEquals(List.of("consume", "keep"), consumes(single, 2));
        assertEquals(1, bottom.item.stackSize);
    }

    @Test void fuelUsesTheActualNeiCacheWithoutChangingVanillaCategories() throws Exception {
        var adapter = new VanillaCraftingAdapter();
        var handler = inertHandler(FuelRecipeHandler.class);
        var cached = handler.new CachedFuelRecipe(new FurnaceRecipeHandler.FuelPair(new ItemStack(Items.coal), 1600));
        assertTrue(adapter.supports(handler));
        assertEquals(handler.getHandlerId(), adapter.categoryId(handler));
        assertEquals("smelting", adapter.categoryId(inertHandler(FurnaceRecipeHandler.class)));
        assertEquals("crafting.shaped", adapter.categoryId(inertHandler(ShapedRecipeHandler.class)));
        assertEquals("crafting.shapeless", adapter.categoryId(inertHandler(ShapelessRecipeHandler.class)));
        RecipeRow fuel = new RecipeRow("fuel", 0, adapter.name());
        VanillaCraftingAdapter.enrichFuel(cached, fuel);
        assertEquals("fuel", fuel.properties.get("type").getAsString());
        assertEquals(1600, fuel.properties.get("burnTimeTicks").getAsInt());
        assertEquals(1600, fuel.json().get("durationTicks").getAsInt());
    }

    private record Ingredients(List<PositionedStack> ingredients) {}
    private enum Process { Inscribe, Press }
    private record Inscription(Process process) { public Process getProcessType() { return process; } }
    private record Tank(Rectangle position, FluidTank tank) {
        Tank(int x, int y, FluidStack fluid) { this(new Rectangle(x, y, 16, 16), new FluidTank(fluid, 64000)); }
    }

    private static <T> T inertHandler(Class<T> type) throws Exception {
        // Handler construction installs GUI hooks, which the headless test worker doesn't need.
        return type.cast(ReflectionFactory.getReflectionFactory()
                .newConstructorForSerialization(type, Object.class.getDeclaredConstructor()).newInstance());
    }

    private static RecipeRow project(String adapter, List<PositionedStack> inputs) {
        // Seed ordinary item rows without initializing NEI's optional GT fluid integration.
        RecipeRow row = new RecipeRow("test", 0, adapter);
        for (int slot = 0; slot < inputs.size(); slot++) {
            var stack = inputs.get(slot);
            JsonArray choices = new JsonArray();
            for (ItemStack item : stack.items) choices.add(GenericNeiAdapter.itemChoice(item.copy(), 10000, false));
            row.input(slot, "item", choices);
        }
        row.output(0, "item", "minecraft:diamond@0", 1, 10000, "result");
        return row;
    }

    private static JsonObject choice(RecipeRow row, int slot) {
        return row.json().getAsJsonArray("inputs").get(slot).getAsJsonObject()
                .getAsJsonArray("choices").get(0).getAsJsonObject();
    }

    private static List<String> consumes(RecipeRow row, int slots) {
        return java.util.stream.IntStream.range(0, slots).mapToObj(i -> choice(row, i).get("consume").getAsString()).toList();
    }

    private static JsonObject output(RecipeRow row, int slot) {
        return row.json().getAsJsonArray("outputs").get(slot).getAsJsonObject();
    }

    private static JsonArray cells(RecipeRow row) {
        return row.json().getAsJsonObject("grid").getAsJsonArray("cells");
    }

    private static void assertFluid(JsonObject output, int amount) {
        assertEquals("fluid", output.get("kind").getAsString());
        assertEquals("fluid:water", output.get("key").getAsString());
        assertEquals(amount, output.get("amount").getAsInt());
    }
}
