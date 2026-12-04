package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.ICraftingHandler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportMode;
import gregtech.api.objects.GTUODimension;
import gregtech.api.objects.GTUOFluid;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.config.ConfigCategory;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;

import static com.neonei.exporter.capture.P1CaptureTest.positioned;
import static org.junit.jupiter.api.Assertions.*;

class Batch3EcosystemTest {
    @BeforeAll static void bootstrap() throws Exception {
        P1BRecipeAdapterTest.bootstrapVanillaRegistries();
    }

    @Test void dataAndLocaleUseIdenticalDomainKeysWithoutProjectingLocaleData(@TempDir Path root) throws Exception {
        var domains = List.of("cropsnh_crops", "mobs_drops", "gt_underground_fluids");
        var built = new AtomicInteger();
        for (var mode : List.of(ExportMode.DATA, ExportMode.ALL, ExportMode.LOCALE)) {
            boolean localeOnly = mode == ExportMode.LOCALE;
            String lang = localeOnly ? "zh_CN" : "en_US";
            Path dump;
            try (var writer = new DumpWriter(root.resolve(mode.jsonName()),
                    mode, lang, new JsonObject())) {
                var rows = new CaptureRows(lang);
                for (String domain : domains) {
                    DomainRows.capture(rows, domain, "mod:entry", 0, localeOnly, () -> localeOnly ? "条目" : "Entry",
                            name -> {
                                built.incrementAndGet();
                                return DomainRows.record(domain, "mod:entry", name, name, Set.of(), new JsonObject());
                            });
                }
                rows.flush(writer);
                dump = writer.finish();
            }
            try (var input = new GZIPInputStream(Files.newInputStream(dump.resolve("locales/" + lang + ".jsonl.gz")));
                 var reader = new java.io.BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                for (String domain : domains) {
                    var locale = new JsonParser().parse(reader.readLine()).getAsJsonObject();
                    assertEquals("domain", locale.get("kind").getAsString());
                    assertEquals(domain + ":mod:entry", locale.get("key").getAsString());
                    assertEquals(localeOnly ? "条目" : "Entry", locale.get("name").getAsString());
                    assertEquals(!localeOnly, Files.exists(dump.resolve("domains/" + domain + ".jsonl.gz")));
                }
                assertNull(reader.readLine());
            }
        }
        assertEquals(6, built.get());
        assertEquals(10, CropsNhDomainCollector.lightBound(4, 10, true));
        assertEquals(7, CropsNhDomainCollector.lightBound(12, 7, false));
    }

    @Test void mobsKeepConditionalDropsAndDoNotChangeSourceStack() throws Exception {
        var stack = new ItemStack(Items.coal, 3);
        var recipe = new Mob(List.of(new Drop(stack, DropType.Normal, 10000, false, false, false, List.of(), List.of()),
                new Drop(stack, DropType.Rare, 600, true, true, true, List.of(new Condition()), List.of("Extra"))));
        var data = MobsInfoDomainCollector.record("TestMob", "Test Mob", recipe, null, 0,
                new CaptureRows("en_US"));
        var details = data.getAsJsonObject("data");
        assertEquals(1, data.getAsJsonArray("linkedItems").size());
        assertEquals("minecraft:coal@0", details.getAsJsonArray("alwaysDrops").get(0).getAsString());
        var rare = details.getAsJsonArray("drops").get(1).getAsJsonObject();
        assertEquals("rare", rare.get("type").getAsString());
        assertEquals(600, rare.get("chance").getAsInt());
        assertEquals(3, rare.get("minAmount").getAsInt());
        assertEquals(3, rare.get("maxAmount").getAsInt());
        assertEquals("Only at night", rare.getAsJsonArray("specialConditions").get(0).getAsString());
        assertEquals(3, stack.stackSize);
    }

    @Test void mobsUseTooltipLinesWithoutCallingUnsupportedDescription(@TempDir Path root) throws Exception {
        var stack = new ItemStack(Items.coal);
        var recipe = new Mob(List.of(new Drop(stack, DropType.Rare, 600, true, true, true,
                List.of(new TooltipCondition()), List.of("Extra"))));
        var rows = new CaptureRows("en_US");
        var data = MobsInfoDomainCollector.record("TestMob", "Test Mob", recipe, null, 0, rows);
        var drop = data.getAsJsonObject("data").getAsJsonArray("drops").get(0).getAsJsonObject();
        assertEquals(new JsonParser().parse("[\"Only for players\", \"Requires a soul\", \"Extra\"]"),
                drop.getAsJsonArray("specialConditions"));
        try (var writer = new DumpWriter(root.resolve("data"), ExportMode.DATA, "en_US", new JsonObject())) {
            rows.flush(writer);
            assertEquals(0, writer.diagnosticsCount());
        }
    }

    @Test void undergroundFluidsKeepAllRegisteredLinksAndUseNeiOdds() throws Exception {
        var dimension = new GTUODimension(new ConfigCategory("fixture"));
        dimension.getFluids().put("water", fluid(3));
        dimension.getFluids().put("lava", fluid(1));
        var row = GtUndergroundFluidCollector.record("0", "Overworld", "Overworld", dimension, 0,
                new CaptureRows("en_US"));
        var links = row.getAsJsonArray("linkedItems");
        assertEquals(List.of("fluid:lava", "fluid:water"), List.of(links.get(0).getAsString(), links.get(1).getAsString()));
        var entries = row.getAsJsonObject("data").getAsJsonArray("fluids");
        assertEquals(2500, entries.get(0).getAsJsonObject().get("chance").getAsInt());
        var water = entries.get(1).getAsJsonObject();
        assertEquals(7500, water.get("chance").getAsInt());
        assertEquals(3, water.get("weight").getAsInt());
        assertEquals(5, water.get("decreasePerOperation").getAsInt());
    }

    @Test void spaceExtractionUsesTheCachedYieldWithoutMutatingTheDisplayFluid() throws Exception {
        FluidStack display = new FluidStack(FluidRegistry.WATER, 0);
        RecipeRow row = new RecipeRow("gas_siphon", 0, "gt5u");
        GtSpaceExtractionRecipeAdapter.projectOutput(row, display, 250);
        var output = row.json().getAsJsonArray("outputs").get(0).getAsJsonObject();
        assertEquals("fluid:water", output.get("key").getAsString());
        assertEquals(250, output.get("amount").getAsInt());
        assertEquals(0, display.amount);
    }

    @Test void witcheryRecognizesStockAndExtrasHandlers() {
        var adapter = WitcheryRecipeAdapter.INSTANCE;
        String stock = "com.emoniph.witchery.integration.NEI";
        String extras = "alkalus.main.nei.NEI_Handler_";
        assertEquals("oven", adapter.machine(stock + "WitchesOvenRecipeHandler"));
        assertEquals("distillery", adapter.machine(stock + "DistilleryRecipeHandler"));
        assertEquals("spinning_wheel", adapter.machine(stock + "SpinningWheelRecipeHandler"));
        assertEquals("kettle", adapter.machine(stock + "KettleRecipeHandler"));
        assertEquals("cauldron", adapter.machine(stock + "CauldronRecipeHandler"));
        assertEquals("oven", adapter.machine(extras + "Oven"));
        assertEquals("distillery", adapter.machine(extras + "Distillery"));
        assertEquals("spinning_wheel", adapter.machine(extras + "SpinningWheel"));
        assertEquals("kettle", adapter.machine(extras + "Kettle"));
        assertEquals("cauldron", adapter.machine(extras + "Cauldron"));
    }

    @Test void witcherySeparatesOvenJarAndFumeAndEnrichesKettle() throws Exception {
        var adapter = WitcheryRecipeAdapter.INSTANCE;
        var oven = new Oven(positioned(Items.coal, 0, 0), positioned(Items.glass_bottle, 0, 0),
                positioned(Items.diamond, 0, 0));
        RecipeRow row = new RecipeRow("fixture", 0, adapter.name());
        WitcheryRecipeAdapter.projectOven(oven, positioned(Items.iron_ingot, 0, 0), row);
        adapter.enrich("oven", oven, null, row);
        var jar = row.json().getAsJsonArray("inputs").get(1).getAsJsonObject()
                .getAsJsonArray("choices").get(0).getAsJsonObject();
        var fume = row.json().getAsJsonArray("outputs").get(1).getAsJsonObject();
        assertEquals("chance", jar.get("consume").getAsString());
        assertEquals(3000, jar.get("chance").getAsInt());
        assertEquals("byproduct", fume.get("role").getAsString());
        assertEquals(3000, fume.get("chance").getAsInt());
        assertEquals("minecraft:glass_bottle@0", row.properties.get("jar").getAsString());

        RecipeRow kettle = new RecipeRow("fixture", 1, adapter.name());
        adapter.enrich("kettle", null, new Kettle(2), kettle);
        assertEquals("#654321", kettle.properties.get("color").getAsString());
        assertEquals(200, kettle.properties.get("altarPower").getAsFloat());
        assertEquals(2, kettle.properties.get("familiar").getAsInt());
    }

    @Test void witcheryDistilleryProjectsAllOutputsWithoutASeparateResult() throws Exception {
        var adapter = WitcheryRecipeAdapter.INSTANCE;
        var outputStacks = new PositionedStack[]{positioned(Items.iron_ingot, 0, 0),
                positioned(Items.coal, 0, 0), null, positioned(Items.diamond, 0, 0)};
        var ingredient = positioned(Items.coal, 0, 0);
        var displayed = List.of(ingredient, outputStacks[0], outputStacks[1], outputStacks[3]);
        var otherStacks = List.of(outputStacks[0], outputStacks[1], outputStacks[3]);
        var cached = new Distillery(outputStacks);
        var handler = (ICraftingHandler) Proxy.newProxyInstance(ICraftingHandler.class.getClassLoader(),
                new Class<?>[]{ICraftingHandler.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getResultStack" -> null;
                    case "getIngredientStacks" -> displayed;
                    case "getOtherStacks" -> otherStacks;
                    case "getAuxiliaryStacks" -> List.of();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        RecipeRow row = new RecipeRow("fixture", 0, adapter.name());
        WitcheryRecipeAdapter.projectDistillery(handler, 0, cached, row);
        adapter.enrich("distillery", cached, null, row);

        var inputs = row.json().getAsJsonArray("inputs");
        assertEquals(1, inputs.size());
        assertEquals("minecraft:coal@0", inputs.get(0).getAsJsonObject().getAsJsonArray("choices")
                .get(0).getAsJsonObject().get("key").getAsString());
        var outputs = row.json().getAsJsonArray("outputs");
        assertEquals(3, outputs.size());
        assertEquals("minecraft:iron_ingot@0", outputs.get(0).getAsJsonObject().get("key").getAsString());
        assertEquals(0, outputs.get(0).getAsJsonObject().get("slot").getAsInt());
        assertEquals("minecraft:coal@0", outputs.get(1).getAsJsonObject().get("key").getAsString());
        assertEquals(1, outputs.get(1).getAsJsonObject().get("slot").getAsInt());
        assertEquals("minecraft:diamond@0", outputs.get(2).getAsJsonObject().get("key").getAsString());
        assertEquals(3, outputs.get(2).getAsJsonObject().get("slot").getAsInt());
        assertEquals(new JsonParser().parse("[\"minecraft:coal@0\", \"minecraft:diamond@0\"]"),
                row.properties.getAsJsonArray("secondaryOutputs"));
    }

    @Test void witcheryCauldronPrefersCachedPowerAndKeepsTheSourceRitual() throws Exception {
        var adapter = WitcheryRecipeAdapter.INSTANCE;
        var ingredient = new ItemStack(Items.coal);
        var source = new WitcheryRecipeAdapter.Ritual(new BrewRegistry(), new BrewAction(new RitualKey()),
                new BrewRecipe(new ItemStack[]{ingredient}));
        RecipeRow cached = new RecipeRow("fixture", 0, adapter.name());
        adapter.enrich("cauldron", new Cauldron(), source, cached);
        assertEquals(180, cached.properties.get("altarPower").getAsInt());
        assertEquals("minecraft:diamond@0", cached.properties.get("ritual").getAsString());

        RecipeRow noSource = new RecipeRow("fixture", 1, adapter.name());
        adapter.enrich("cauldron", new Cauldron(), null, noSource);
        assertEquals(180, noSource.properties.get("altarPower").getAsInt());

        RecipeRow stock = new RecipeRow("fixture", 2, adapter.name());
        adapter.enrich("cauldron", new Object(), source, stock);
        assertEquals(25, stock.properties.get("altarPower").getAsInt());
        assertEquals("minecraft:diamond@0", stock.properties.get("ritual").getAsString());
    }

    private static GTUOFluid fluid(int weight) {
        var result = new GTUOFluid(new ConfigCategory("fluid"));
        result.Chance = weight;
        result.MinAmount = 100;
        result.MaxAmount = 200;
        return result;
    }

    private record Mob(List<Drop> mOutputs) {
        private static final String entityName = "TestMob";
        private static final float maxEntityHealth = 20;
        private static final boolean isPeacefulAllowed = false, alwaysinfernal = false, infernalityAllowed = true;
    }
    private enum DropType { Normal, Rare }
    private record Drop(ItemStack stack, DropType type, int chance, boolean lootable, boolean playerOnly,
                        boolean variableChance, List<?> chanceModifiers, List<String> additionalInfo) {}
    private static final class Condition { public String getDescription() { return "Only at night"; } }
    private static final class TooltipCondition {
        public void applyTooltip(List<String> lines) {
            lines.add("Only for players");
            lines.add(null);
            lines.add(" \t");
            lines.add("Requires a soul");
        }

        public String getDescription() { throw new UnsupportedOperationException(); }
    }

    private record Kettle(int familiarType) {
        public float getRequiredPower() { return 200; }
        public int getColor() { return 0x654321; }
    }

    private static final class Cauldron { public int getPower() { return 180; } }
    static final class BrewRegistry { public int getAltarPower(ItemStack stack) { return 25; } }
    private record BrewAction(RitualKey ITEM_KEY) {}
    private record BrewRecipe(ItemStack[] ingredients) {}
    private static final class RitualKey { public ItemStack toStack() { return new ItemStack(Items.diamond); } }
    private record Oven(PositionedStack ingred, PositionedStack jar, PositionedStack byproduct) {}

    private record Distillery(PositionedStack[] outputs) {}
}
