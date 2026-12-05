package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import com.google.gson.JsonObject;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportMode;
import gregtech.nei.GTNEIImprintHandler;
import net.minecraft.init.Items;
import net.minecraft.item.EnumRarity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.reflect.ReflectionFactory;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static com.neonei.exporter.capture.P1CaptureTest.positioned;
import static org.junit.jupiter.api.Assertions.*;

class D1RecipeAdapterTest {
    @BeforeAll static void bootstrap() throws Exception {
        P1BRecipeAdapterTest.bootstrapVanillaRegistries();
    }

    @Test void lootBagsProjectEveryConfiguredDropWithItsOwnWeight() throws Exception {
        assertEquals(3333, LootBagRecipeAdapter.chanceBps(1, 3));
        assertEquals(6667, LootBagRecipeAdapter.chanceBps(2, 3));
        assertEquals(1, LootBagRecipeAdapter.chanceBps(1, Integer.MAX_VALUE));
        assertEquals(10000, LootBagRecipeAdapter.chanceBps(Integer.MAX_VALUE, 1));
        assertNull(LootBagRecipeAdapter.chanceBps(4, 0));

        var source = new ItemStack(Items.coal, 1);
        var cache = new LootCache(new LootGroup(List.of(new Drop("coal", source, 8, 2, true, 3),
                new Drop("diamond", new ItemStack(Items.diamond), 1, 1, false, 0))),
                List.of(positioned(Items.paper, 0, 0)));
        var row = new RecipeRow("bag", 0, "lootbags");
        assertTrue(LootBagRecipeAdapter.projectDrops(cache, row, new CaptureRows("en_US"), "bag", 0));
        assertEquals("minecraft:paper@0", choice(row, 0).get("key").getAsString());
        var props = row.properties;
        assertEquals(7, props.get("groupId").getAsInt());
        assertEquals("Stockpile", props.get("groupName").getAsString());
        assertEquals("rare", props.get("rarity").getAsString());
        assertEquals(2, props.get("minItems").getAsInt());
        assertEquals(5, props.get("maxItems").getAsInt());
        assertEquals(3, props.get("maxWeight").getAsInt());
        assertTrue(props.get("combineWithTrash").getAsBoolean());
        assertEquals(12, props.get("trashGroup").getAsInt());
        assertEquals(CaptureRows.object("id", "coal", "item", "minecraft:coal@0", "amount", 8, "weight", 2,
                "chanceBps", 6667, "isRandomAmount", true, "limitedDropCount", 3, "itemGroup", "shared"),
                props.getAsJsonArray("drops").get(0));
        assertEquals("minecraft:diamond@0", output(row, 1).get("key").getAsString());
        assertEquals(3333, output(row, 1).get("chance").getAsInt());
        assertEquals(1, source.stackSize);
    }

    @Test void gendustryReadsScalaComponentsWithoutDependingOnScala() throws Exception {
        var fluid = new FluidStack(FluidRegistry.WATER, 275);
        var cache = new MachineCache(ScalaList.of(new PowerComponent(3.25f), new FluidComponent(fluid)));

        for (String machine : List.of("extractor", "liquifier", "mutagen_producer")) {
            var producer = new RecipeRow(machine, 0, "gendustry");
            GendustryRecipeAdapter.projectComponents(machine, cache, producer);
            assertEquals(machine, producer.properties.get("machine").getAsString());
            assertEquals(3.25f, producer.properties.get("energyMj").getAsFloat());
            assertEquals(33, producer.properties.get("energyRf").getAsInt());
            assertEquals("fluid:water", output(producer, 0).get("key").getAsString());
            assertEquals(275, output(producer, 0).get("amount").getAsInt());
            assertEquals(0, producer.json().getAsJsonArray("inputs").size());
        }

        var mutatron = new RecipeRow("mutatron", 0, "gendustry");
        GendustryRecipeAdapter.projectComponents("mutatron", cache, mutatron);
        GendustryRecipeAdapter.appendRequirements(ScalaList.of("Requires a forest", "At night"), mutatron);
        assertEquals("fluid:water", choice(mutatron, 0).get("key").getAsString());
        assertEquals(275, choice(mutatron, 0).get("amount").getAsInt());
        assertEquals(0, mutatron.json().getAsJsonArray("outputs").size());
        assertEquals("At night", mutatron.notes.get(1).getAsString());
        assertEquals(275, fluid.amount);
    }

    @Test void vendingMachineKeepsReusableInputsAndIsolatesBrokenConditions(@TempDir Path root) throws Exception {
        var row = new RecipeRow("trade", 0, "vendingmachine");
        var rows = new CaptureRows("en_US");
        var condition = new TradeCondition();
        var trade = new TradeCache(List.of(positioned(Items.gold_ingot, 0, 0)),
                List.of(positioned(Items.paper, 0, 0)), List.of(positioned(Items.coal, 0, 0),
                positioned(Items.diamond, 0, 0)), List.of(new BrokenCondition(), condition));
        VendingMachineRecipeAdapter.projectTrade(trade, row, rows, "trade", 0);
        assertEquals("consume", choice(row, 0).get("consume").getAsString());
        assertEquals("keep", choice(row, 1).get("consume").getAsString());
        assertEquals("minecraft:paper@0", choice(row, 1).get("key").getAsString());
        assertEquals("minecraft:coal@0", output(row, 0).get("key").getAsString());
        assertEquals("minecraft:diamond@0", output(row, 1).get("key").getAsString());
        var conditions = row.properties.getAsJsonArray("conditions");
        assertTrue(conditions.get(0).getAsJsonObject().get("nbt").isJsonNull());
        var entry = conditions.get(1).getAsJsonObject();
        assertEquals(condition.getClass().getName(), entry.get("class").getAsString());
        assertEquals(CaptureRows.object("type", "int", "value", "7"),
                entry.getAsJsonObject("nbt").getAsJsonObject("value").get("threshold"));
        try (var writer = new DumpWriter(root.resolve("data"), ExportMode.DATA, "en_US", new JsonObject())) {
            rows.flush(writer);
            assertEquals(1, writer.diagnosticsCount());
        }
    }

    @Test void etFuturumFurnacesProjectSmeltingWith100TickDuration() {
        var handler = handler();
        for (var type : Map.of("BlastFurnaceRecipeHandler", "blast_furnace", "SmokerRecipeHandler", "smoker").entrySet()) {
            String furnace = VanillaCraftingAdapter.furnaceType("ganymedes01.etfuturum.compat.nei." + type.getKey());
            var row = new RecipeRow(handler.getHandlerId(), 0, "vanilla_crafting");
            VanillaCraftingAdapter.projectFurnace(handler, 0, row, furnace);
            assertEquals(100, row.json().get("durationTicks").getAsInt());
            assertEquals(type.getValue(), row.properties.get("furnaceType").getAsString());
            assertEquals("minecraft:coal@0", choice(row, 0).get("key").getAsString());
            assertEquals("minecraft:diamond@0", output(row, 0).get("key").getAsString());
        }
    }

    @Test void ae2WorldCraftingDeduplicatesByIngredientsOutputsAndInstructions() throws Exception {
        var cache = new WorldCache(Map.of("first", "Drop it in water", "second", "Find it in a meteorite"),
                List.of("first", "second"), List.of("Drop it in water", "Example text"));
        var adapter = Ae2RecipeAdapter.INSTANCE;
        assertEquals("world", adapter.machine("appeng.integration.modules.NEIHelpers.NEIWorldCraftingHandler"));
        var keys = new HashSet<JsonObject>();
        for (int target : List.of(0, 0, 1)) {
            var row = new RecipeRow("world", keys.size(), "ae2");
            GenericNeiAdapter.project(handler(), 0, row);
            Ae2RecipeAdapter.enrichWorld(cache, target, row, "world", new CaptureRows("en_US"));
            assertTrue(row.properties.get("worldCrafting").getAsBoolean());
            assertEquals(cache.details.get(cache.offsets.get(target)), row.notes.get(0).getAsString());
            assertEquals(target == 0 ? 2 : 3, row.notes.size());
            keys.add(Ae2RecipeAdapter.worldKey(row));
        }
        assertEquals(2, keys.size());
    }

    @Test void gregTechRecognizesImprintingAndUsesItsOwnCategory() throws Exception {
        var type = GTNEIImprintHandler.class;
        var handler = type.cast(ReflectionFactory.getReflectionFactory()
                .newConstructorForSerialization(type, Object.class.getDeclaredConstructor()).newInstance());
        var adapter = GtRecipeAdapter.INSTANCE;
        assertTrue(adapter.supports(handler));
        assertFalse(new VanillaCraftingAdapter().supports(handler));
        assertEquals(handler.getHandlerId(), adapter.categoryId(handler));
        assertEquals("gt5u", adapter.name());
        var row = new RecipeRow(adapter.categoryId(handler), 0, adapter.name());
        GtRecipeAdapter.projectImprint(handler(), 0, row);
        assertEquals("circuit_imprinting", row.properties.get("type").getAsString());
        assertEquals("minecraft:diamond@0", output(row, 0).get("key").getAsString());
    }

    private static ICraftingHandler handler() {
        return (ICraftingHandler) Proxy.newProxyInstance(ICraftingHandler.class.getClassLoader(),
                new Class<?>[]{ICraftingHandler.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getHandlerId" -> "fixture";
                    case "getResultStack" -> positioned(Items.diamond, 0, 0);
                    case "getIngredientStacks" -> List.of(positioned(Items.coal, 0, 0));
                    case "getOtherStacks", "getAuxiliaryStacks" -> List.of();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static JsonObject choice(RecipeRow row, int slot) {
        return row.json().getAsJsonArray("inputs").get(slot).getAsJsonObject().getAsJsonArray("choices")
                .get(0).getAsJsonObject();
    }

    private static JsonObject output(RecipeRow row, int slot) {
        return row.json().getAsJsonArray("outputs").get(slot).getAsJsonObject();
    }

    private record LootCache(LootGroup lootGroup, List<PositionedStack> input) {}
    private record LootGroup(List<Drop> drops) {
        public int getGroupID() { return 7; }
        public String getGroupName() { return "Stockpile"; }
        public EnumRarity getGroupRarity() { return EnumRarity.rare; }
        public int getMinItems() { return 2; }
        public int getMaxItems() { return 5; }
        public int getMaxWeight() { return 3; }
        public boolean getCombineWithTrash() { return true; }
        public int getTrashGroup() { return 12; }
        public List<Drop> getDrops() { return drops; }
    }
    private record Drop(String id, ItemStack stack, int amount, int weight, boolean random, int limit) {
        public String getIdentifier() { return id; }
        public ItemStack getItemStack() { return stack; }
        public int getAmount() { return amount; }
        public int getChance() { return weight; }
        public boolean getIsRandomAmount() { return random; }
        public int getLimitedDropCount() { return limit; }
        public String getItemDropGroup() { return "shared"; }
    }

    private record MachineCache(ScalaList components) {}
    private record PowerComponent(float power) {}
    private record FluidComponent(FluidStack fStack) {}
    private record ScalaList(Object value, ScalaList next) {
        static ScalaList of(Object... entries) {
            var list = new ScalaList(null, null);
            for (int i = entries.length - 1; i >= 0; i--) list = new ScalaList(entries[i], list);
            return list;
        }
        public boolean isEmpty() { return next == null; }
        public Object head() { return value; }
        public ScalaList tail() { return next; }
    }

    private record TradeCache(List<PositionedStack> inputs, List<PositionedStack> ncInputs, List<PositionedStack> outputs,
                              List<?> requirements) {}
    private static final class TradeCondition {
        public NBTTagCompound writeToNBT(NBTTagCompound unused) {
            var result = new NBTTagCompound();
            result.setInteger("threshold", 7);
            return result;
        }
    }
    private static final class BrokenCondition {
        public NBTTagCompound writeToNBT(NBTTagCompound unused) { throw new IllegalStateException("fixture"); }
    }

    private record WorldCache(Map<String, String> details, List<String> offsets, List<String> displayStrings) {}
}
