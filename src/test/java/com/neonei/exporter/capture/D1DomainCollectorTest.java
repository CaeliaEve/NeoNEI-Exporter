package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportMode;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.common.SmallOreBuilder;
import gregtech.common.WorldgenGTOreSmallPieces;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.reflect.ReflectionFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

class D1DomainCollectorTest {
    @BeforeAll static void bootstrap() throws Exception {
        P1BRecipeAdapterTest.bootstrapVanillaRegistries();
    }

    @Test void smallOresFormatPerDimensionHeightsAndReadOnlyNamesInLocaleMode(@TempDir Path root) throws Exception {
        var ore = smallOre();
        ore.material = (IOreMaterial) Proxy.newProxyInstance(IOreMaterial.class.getClassLoader(),
                new Class<?>[]{IOreMaterial.class}, (proxy, method, args) -> {
                    assertEquals("getLocalizedName", method.getName());
                    return ore.localizedName;
                });

        var links = new java.util.TreeSet<>(List.of("minecraft:coal@0", "minecraft:coal@1", "minecraft:redstone@0"));
        var material = CaptureRows.object("id", "TestOre", "name", "Test Ore", "ore", "minecraft:coal@0",
                "dust", "minecraft:redstone@0", "gem", null);
        Path data = capture(root, ExportMode.DATA, "en_US", rows -> DomainRows.emit(rows,
                GtSmallOreCollector.record(ore, ore.localizedName, links, material), new JsonArray()));
        var record = read(data, "domains/gt_small_ores.jsonl.gz");
        assertEquals("ore.small.test", record.get("id").getAsString());
        var payload = record.getAsJsonObject("data");
        assertEquals(5, payload.get("minY").getAsInt());
        assertEquals(64, payload.get("maxY").getAsInt());
        assertEquals(16, payload.get("amount").getAsInt());
        assertEquals(16, payload.get("weight").getAsInt());
        assertEquals(0.375f, payload.get("density").getAsFloat());
        assertEquals("None", payload.get("biome").getAsString());
        assertTrue(payload.get("enabled").getAsBoolean());
        assertFalse(payload.get("generatesBigOre").getAsBoolean());
        assertEquals(CaptureRows.object("id", "Nether", "minY", 12, "maxY", 40),
                payload.getAsJsonArray("dimensions").get(0));
        assertEquals("Overworld", payload.getAsJsonArray("dimensions").get(1).getAsJsonObject().get("id").getAsString());
        assertEquals(material, payload.get("material"));
        assertEquals(DomainRows.strings(links), record.get("linkedItems"));
        assertEquals(1, ore.dimensionReads);

        ore.localizedName = "\u6d4b\u8bd5\u77ff\u77f3";
        Path locale = capture(root, ExportMode.LOCALE, "zh_CN", rows -> GtSmallOreCollector.capture(ore, 0, true, rows));
        assertFalse(Files.exists(locale.resolve("domains/gt_small_ores.jsonl.gz")));
        var label = read(locale, "locales/zh_CN.jsonl.gz");
        assertEquals(read(data, "locales/en_US.jsonl.gz").get("key"), label.get("key"));
        assertEquals(ore.localizedName, label.get("name").getAsString());
        assertEquals(1, ore.dimensionReads);
    }

    @Test void tConstructMatchesPatternSetsAndLocalizesAbilityWithoutReadingStats(@TempDir Path root) throws Exception {
        var tool = new Tool();
        assertEquals(List.of(2, 10), TConstructMaterialCollector.orderedMaterials(Map.of(10, tool, 2, tool))
                .stream().map(Map.Entry::getKey).toList());
        var shard = new ItemStack(Items.diamond);
        var pattern = new Pattern(List.of(new ItemKey(Items.coal, 1, 2, "alias"),
                        new ItemKey(Items.redstone, 0, 1, "unregistered")),
                Map.of("alias", new MaterialSet(shard, new ItemStack(Items.stick), 10)));
        Path data = capture(root, ExportMode.DATA, "en_US", rows -> {
            var items = TConstructMaterialCollector.links(pattern, rows);
            TConstructMaterialCollector.capture(10, tool, 0, false, rows,
                    () -> new Bow(20, 1.5f, 120), () -> new Arrow(0.6f, 0.1f, 0.8f), () -> items.get(10));
        });
        var record = read(data, "domains/tconstruct_materials.jsonl.gz");
        var payload = record.getAsJsonObject("data");
        assertEquals("10", record.get("id").getAsString());
        assertEquals("Test Material", record.get("name").getAsString());
        assertEquals("#01AFB0", payload.get("primaryColorHex").getAsString());
        assertEquals("testMaterial", payload.get("name").getAsString());
        assertEquals(500, payload.get("durability").getAsInt());
        assertEquals(20, payload.getAsJsonObject("bow").get("drawspeed").getAsInt());
        assertEquals(0.8f, payload.getAsJsonObject("arrow").get("accuracy").getAsFloat());
        assertEquals(DomainRows.strings(List.of("minecraft:coal@1", "minecraft:diamond@0", "minecraft:stick@0")),
                payload.get("items"));
        assertEquals(payload.get("items"), record.get("linkedItems"));

        var localized = new Object() {
            public String localizedName() { return "\u6d4b\u8bd5\u6750\u6599"; }
            public String ability() { return "\u575a\u56fa"; }
        };
        Path locale = capture(root, ExportMode.LOCALE, "zh_CN", rows -> TConstructMaterialCollector.capture(
                10, localized, 0, true, rows, () -> fail("bow stats"), () -> fail("arrow stats"), () -> fail("items")));
        var label = read(locale, "locales/zh_CN.jsonl.gz");
        assertEquals(read(data, "locales/en_US.jsonl.gz").get("key"), label.get("key"));
        assertEquals(localized.localizedName(), label.get("name").getAsString());
        assertEquals(localized.ability(), label.getAsJsonArray("tooltip").get(0).getAsString());
        assertFalse(Files.exists(locale.resolve("domains/tconstruct_materials.jsonl.gz")));
    }

    private static TestOre smallOre() throws Exception {
        // Avoid registering the fixture in GregTech's global world generation state.
        var type = TestOre.class;
        var ore = type.cast(ReflectionFactory.getReflectionFactory()
                .newConstructorForSerialization(type, Object.class.getDeclaredConstructor()).newInstance());
        set(ore, WorldgenGTOreSmallPieces.class.getSuperclass(), "mWorldGenName", "ore.small.test");
        set(ore, WorldgenGTOreSmallPieces.class.getSuperclass(), "mEnabled", true);
        set(ore, WorldgenGTOreSmallPieces.class, "mMinY", (short) 5);
        set(ore, WorldgenGTOreSmallPieces.class, "mMaxY", (short) 64);
        set(ore, WorldgenGTOreSmallPieces.class, "mAmount", (short) 16);
        set(ore, WorldgenGTOreSmallPieces.class, "mBiome", "None");
        ore.localizedName = "Test Ore";
        return ore;
    }

    private static void set(Object target, Class<?> owner, String name, Object value) throws Exception {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static final class TestOre extends WorldgenGTOreSmallPieces {
        private IOreMaterial material;
        private String localizedName;
        private int dimensionReads;
        private TestOre(SmallOreBuilder builder) { super(builder); }
        @Override public IOreMaterial getMaterial() { return material; }
        @Override public float getDensity() { return 0.375f; }
        @Override public Set<String> getAllowedDimensions() {
            dimensionReads++;
            return Set.of("Overworld", "Nether");
        }
        @Override public int getMinY(String dimension) { return "Nether".equals(dimension) ? 12 : super.getMinY(dimension); }
        @Override public int getMaxY(String dimension) { return "Nether".equals(dimension) ? 40 : super.getMaxY(dimension); }
    }

    private static final class Tool {
        public String name() { return "testMaterial"; }
        public String localizedName() { return "Test Material"; }
        public int durability() { return 500; }
        public int toolSpeed() { return 600; }
        public int attack() { return 3; }
        public int harvestLevel() { return 2; }
        public float handleDurability() { return 1.25f; }
        public int reinforced() { return 1; }
        public float shoddy() { return 0.3f; }
        public String style() { return "green"; }
        public int primaryColor() { return 0xFF01AFB0; }
        public String ability() { return "Reinforced"; }
    }

    private record Pattern(List<ItemKey> materials, Map<String, MaterialSet> materialSets) {}
    private record ItemKey(Item item, int damage, int value, String key) {}
    private record MaterialSet(ItemStack shard, ItemStack rod, int materialID) {}
    private record Bow(int drawspeed, float flightSpeedMax, int durability) {}
    private record Arrow(float mass, float breakChance, float accuracy) {}

    @FunctionalInterface
    private interface Capture {
        void run(CaptureRows rows) throws Exception;
    }

    private static Path capture(Path root, ExportMode mode, String language, Capture step)
            throws Exception {
        try (var writer = new DumpWriter(root.resolve(mode.jsonName()), mode, language, new JsonObject())) {
            var rows = new CaptureRows(language);
            step.run(rows);
            rows.flush(writer);
            long diagnostics = writer.diagnosticsCount();
            Path dump = writer.finish();
            if (diagnostics != 0) fail(Files.readString(dump.resolve("diagnostics.jsonl")));
            return dump;
        }
    }

    private static JsonObject read(Path dump, String file) throws Exception {
        try (var gzip = new GZIPInputStream(Files.newInputStream(dump.resolve(file)));
             var reader = new BufferedReader(new InputStreamReader(gzip, StandardCharsets.UTF_8))) {
            var row = new JsonParser().parse(reader.readLine()).getAsJsonObject();
            assertNull(reader.readLine());
            return row;
        }
    }
}
