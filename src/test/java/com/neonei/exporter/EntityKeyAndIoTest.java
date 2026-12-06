package com.neonei.exporter;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.io.EntityKey;
import com.neonei.exporter.io.TarWriter;
import com.neonei.exporter.io.TypedNbt;
import com.neonei.exporter.job.ExportMode;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagFloat;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class EntityKeyAndIoTest {
    @TempDir Path temp;

    @Test
    void entityKeysPreserveRegistryAndFullMetadata() {
        String item = EntityKey.itemKey("Mod:Pack:Item Name", 65535, null);
        assertEquals("Mod:Pack:Item Name@65535", item);
        assertEquals("mod:item@32767", EntityKey.itemKey("mod:item", 32767, new byte[0]));
        assertEquals("mod:item@-2147483648", EntityKey.itemKey("mod:item", Integer.MIN_VALUE, null));
        byte[] abc = "abc".getBytes(UTF_8);
        assertEquals(item + "#ba7816bf8f01cfea", EntityKey.itemKey("Mod:Pack:Item Name", 65535, abc));
        assertEquals("fluid:Molten:Steel#ba7816bf8f01cfea", EntityKey.fluidKey("Molten:Steel", abc));
        assertEquals("i_968c5947068296b6", EntityKey.itemIconKey(item));
        assertEquals("f_eeb73ffd1974c7fe", EntityKey.fluidIconKey(EntityKey.fluidKey("Molten:Steel", null)));
        assertEquals("b_ba7816bf8f01cfea", EntityKey.blockTextureKey(abc));
    }

    @Test
    void nbtCanonicalizationPreservesListOrderAndExactNumericTypes() {
        NBTTagList longs = new NBTTagList();
        longs.appendTag(new NBTTagLong(Long.MIN_VALUE));
        longs.appendTag(new NBTTagLong(42));
        NBTTagCompound a = new NBTTagCompound();
        a.setTag("z", longs);
        a.setByte("A", (byte) 42);
        NBTTagCompound b = new NBTTagCompound();
        b.setByte("A", (byte) 42);
        b.setTag("z", longs.copy());

        byte[] canonical = TypedNbt.canonicalBytes(a);
        assertEquals("""
                {"type":"compound","value":{"A":{"type":"byte","value":"42"},"z":{"element":"long","type":"list","value":[{"type":"long","value":"-9223372036854775808"},{"type":"long","value":"42"}]}}}\
                """, new String(canonical, UTF_8));
        assertArrayEquals(canonical, TypedNbt.canonicalBytes(b));
        assertEquals(EntityKey.itemKey("mod:item", 0, canonical),
                EntityKey.itemKey("mod:item", 0, TypedNbt.canonicalBytes(b)));
        b.setInteger("A", 42);
        assertNotEquals(EntityKey.itemKey("mod:item", 0, canonical),
                EntityKey.itemKey("mod:item", 0, TypedNbt.canonicalBytes(b)));
        assertEquals(2, longs.tagCount());
        assertEquals("7fc01234", TypedNbt.encode(new NBTTagFloat(Float.intBitsToFloat(0x7fc01234)))
                .getAsJsonObject().get("value").getAsString());
        assertEquals("8000000000000000", TypedNbt.encode(new NBTTagDouble(-0.0))
                .getAsJsonObject().get("value").getAsString());
        assertTrue(TypedNbt.encode(null).isJsonNull());
        assertArrayEquals(new byte[0], TypedNbt.canonicalBytes(null));
    }

    @Test
    void nbtRejectsExcessiveNestingAndNodesWithoutCopyingTheWholeTree() {
        NBTTagList circular = new NBTTagList();
        circular.appendTag(circular);
        assertThrows(IllegalArgumentException.class, () -> TypedNbt.encode(circular));
        assertEquals(1, circular.tagCount());
        assertThrows(IllegalArgumentException.class, () -> TypedNbt.encode(new NBTTagIntArray(new int[65_536])));
    }

    @Test
    void tarRoundTripsPaddedAndEmptyEntries() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] data = new byte[513];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        String nested = "a".repeat(120) + "/icon.png";
        try (TarWriter writer = new TarWriter(output)) {
            writer.addEntry("i_968c5947068296b6.png", data);
            writer.addEntry(nested, new byte[0]);
        }
        Map<String, byte[]> entries = readTar(output.toByteArray());
        assertEquals(List.of("i_968c5947068296b6.png", nested), List.copyOf(entries.keySet()));
        assertArrayEquals(data, entries.get("i_968c5947068296b6.png"));
        assertArrayEquals(new byte[0], entries.get(nested));
    }

    @Test
    void dumpPublishesManifestAndCompletedStreamsTogether() throws IOException {
        Path dump = temp.resolve("sample");
        Path staging = temp.resolve("sample.tmp");
        JsonObject item = row("name", "Steel\nIngot");
        item.add("nbt", null);
        JsonObject diagnostic = row("code", "test_warning");
        String icon = EntityKey.itemIconKey("mod:steel@0");
        JsonObject environment = row("mcVersion", "1.7.10");

        try (DumpWriter writer = new DumpWriter(dump, ExportMode.ALL, "en_US", environment)) {
            writer.write(DumpWriter.Section.ITEMS, item);
            writer.write(DumpWriter.Section.ITEMS, row("name", "Tin"));
            writer.writeDomain("gt_materials", row("id", "Steel"));
            writer.writeLocale("zh_CN", row("name", "\u94a2"));
            writer.writeIcon(icon, new byte[]{0, 1, 2});
            writer.writeDiagnostic(diagnostic);
            assertTrue(Files.isDirectory(staging));
            assertFalse(Files.exists(staging.resolve("manifest.json")));
            assertFalse(Files.exists(dump));
            assertEquals(dump, writer.finish());
        }

        assertFalse(Files.exists(staging));
        assertEquals(item + "\n{\"name\":\"Tin\"}\n", ungzip(dump.resolve("items.jsonl.gz")));
        assertEquals("", ungzip(dump.resolve("recipes.jsonl.gz")));
        assertEquals("{\"id\":\"Steel\"}\n", ungzip(dump.resolve("domains/gt_materials.jsonl.gz")));
        assertEquals("{\"name\":\"\u94a2\"}\n", ungzip(dump.resolve("locales/zh_CN.jsonl.gz")));
        assertEquals(diagnostic + "\n", Files.readString(dump.resolve("diagnostics.jsonl")));
        assertArrayEquals(new byte[]{0, 1, 2}, readTar(Files.readAllBytes(dump.resolve("icons.tar"))).get(icon + ".png"));
        assertFalse(Files.exists(dump.resolve("block_textures.tar")));
        assertFalse(Files.exists(dump.resolve("animations.json")));
        JsonObject manifest = new JsonParser().parse(Files.readString(dump.resolve("manifest.json"))).getAsJsonObject();
        assertEquals("neonei.dump", manifest.get("format").getAsString());
        assertEquals(1, manifest.get("version").getAsInt());
        assertEquals("sample", manifest.get("dumpId").getAsString());
        assertEquals("all", manifest.get("mode").getAsString());
        assertEquals(environment, manifest.get("environment"));
        JsonObject counts = manifest.getAsJsonObject("counts");
        assertEquals(2, counts.get("items").getAsInt());
        for (String count : List.of("domains", "locales", "icons", "diagnostics")) {
            assertEquals(1, counts.get(count).getAsInt(), count);
        }
    }

    @Test
    void publishesAnimationSequencesAndDeduplicatesTarFrames(@TempDir Path root) throws IOException {
        String item = "i_0123456789abcdef", block = "b_fedcba9876543210";
        String itemFrame = item + "_f01", blockFrame = block + "_f01";
        byte[] base = {1, 2, 3}, frame = {4, 5, 6};
        Path dump = root.resolve("animated"), staging = root.resolve("animated.tmp");
        try (DumpWriter writer = new DumpWriter(dump, ExportMode.ALL, "en_US", new JsonObject())) {
            writer.writeIcon(item, base);
            writer.writeIcon(itemFrame, frame);
            writer.writeIcon(itemFrame, new byte[]{99});
            writer.writeBlockTexture(block, base);
            writer.writeBlockTexture(blockFrame, frame);
            writer.writeBlockTexture(blockFrame, new byte[]{99});
            writer.writeAnimation(item, List.of(item, itemFrame, item), new int[]{50, 200, 100});
            writer.writeAnimation(item, List.of(item, itemFrame), new int[]{50, 50});
            writer.writeAnimation(block, List.of(block, blockFrame), new int[]{75, 125});

            assertThrows(IllegalArgumentException.class, () -> writer.writeIcon(item + "_f1", frame));
            assertThrows(IllegalArgumentException.class, () -> writer.writeBlockTexture(block + "_f001", frame));
            assertThrows(IllegalArgumentException.class,
                    () -> writer.writeAnimation(itemFrame, List.of(item, itemFrame), new int[]{50, 50}));
            assertThrows(IllegalArgumentException.class,
                    () -> writer.writeAnimation(item, List.of(item, item + "_f1"), new int[]{50, 50}));
            assertThrows(IllegalArgumentException.class,
                    () -> writer.writeAnimation(item, List.of(item), new int[]{50}));
            assertThrows(IllegalArgumentException.class,
                    () -> writer.writeAnimation(item, List.of(item, itemFrame), new int[]{50}));
            assertThrows(IllegalArgumentException.class,
                    () -> writer.writeAnimation(item, List.of(item, itemFrame), new int[]{50, 0}));

            assertFalse(Files.exists(dump));
            assertFalse(Files.exists(staging.resolve("animations.json")));
            writer.finish();
        }
        assertFalse(Files.exists(staging));
        assertFalse(Files.exists(dump.resolve("animations.json.part")));
        assertEquals(new JsonParser().parse("""
                {
                  "i_0123456789abcdef": {
                    "frames": ["i_0123456789abcdef", "i_0123456789abcdef_f01", "i_0123456789abcdef"],
                    "frameTimesMs": [50, 200, 100]
                  },
                  "b_fedcba9876543210": {
                    "frames": ["b_fedcba9876543210", "b_fedcba9876543210_f01"],
                    "frameTimesMs": [75, 125]
                  }
                }
                """), new JsonParser().parse(Files.readString(dump.resolve("animations.json"))));
        for (var archive : Map.of("icons.tar", item, "block_textures.tar", block).entrySet()) {
            var entries = readTar(Files.readAllBytes(dump.resolve(archive.getKey())));
            assertEquals(List.of(archive.getValue() + ".png", archive.getValue() + "_f01.png"),
                    List.copyOf(entries.keySet()));
            assertArrayEquals(frame, entries.get(archive.getValue() + "_f01.png"));
        }
        var manifest = new JsonParser().parse(Files.readString(dump.resolve("manifest.json"))).getAsJsonObject();
        assertEquals(2, manifest.getAsJsonObject("counts").get("icons").getAsInt());

        Path extended = root.resolve("animated-128");
        try (DumpWriter writer = new DumpWriter(extended, ExportMode.ALL, "en_US", new JsonObject())) {
            writer.writeIcon(item, base);
            writer.writeIcon(item + "_f102", frame);
            writer.writeBlockTexture(block, base);
            writer.writeBlockTexture(block + "_f127", frame);
            writer.writeAnimation(item, List.of(item, item + "_f102"), new int[]{50, 50});
            writer.writeAnimation(block, List.of(block, block + "_f127"), new int[]{150, 150});
            assertThrows(IllegalArgumentException.class, () -> writer.writeIcon(item + "_f001", frame));
            assertThrows(IllegalArgumentException.class, () -> writer.writeBlockTexture(block + "_f1000", frame));
            writer.finish();
        }
        assertTrue(Files.exists(extended.resolve("animations.json")));
    }

    @Test
    void lazilyWritesAndDeduplicatesBlockTexturesInDataAndAll() throws IOException {
        String first = "b_0123456789abcdef", second = "b_fedcba9876543210";
        byte[] firstPng = {0, 1, 2};
        byte[] secondPng = {3, 4, 5};
        for (ExportMode mode : List.of(ExportMode.DATA, ExportMode.ALL)) {
            Path dump = temp.resolve(mode.jsonName());
            Path staging = temp.resolve(mode.jsonName() + ".tmp");
            try (DumpWriter writer = new DumpWriter(dump, mode, "en_US", new JsonObject())) {
                for (String invalid : List.of("i_0123456789abcdef", "b_0123456789abcdeF",
                        "b_0123456789abcde", "b_0123456789abcdef\n", "../" + first)) {
                    assertThrows(IllegalArgumentException.class, () -> writer.writeBlockTexture(invalid, firstPng));
                }
                assertFalse(Files.exists(staging.resolve("block_textures.tar")));

                writer.writeBlockTexture(first, firstPng);
                assertTrue(Files.exists(staging.resolve("block_textures.tar")));
                writer.writeBlockTexture(first, new byte[]{99});
                writer.writeBlockTexture(second, secondPng);
                if (mode == ExportMode.ALL) writer.writeIcon("i_0123456789abcdef", firstPng);
                writer.finish();
            }
            var archive = readTar(Files.readAllBytes(dump.resolve("block_textures.tar")));
            assertEquals(List.of(first + ".png", second + ".png"), List.copyOf(archive.keySet()));
            assertArrayEquals(firstPng, archive.get(first + ".png"));
            assertArrayEquals(secondPng, archive.get(second + ".png"));
            var manifest = new JsonParser().parse(Files.readString(dump.resolve("manifest.json"))).getAsJsonObject();
            assertEquals(mode == ExportMode.ALL ? 1 : 0, manifest.getAsJsonObject("counts").get("icons").getAsInt());
            assertEquals(mode == ExportMode.ALL, Files.exists(dump.resolve("icons.tar")));
        }
    }

    @Test
    void rejectsBlockTexturesInIconsAndLocaleModes() throws IOException {
        for (ExportMode mode : List.of(ExportMode.ICONS, ExportMode.LOCALE)) {
            Path dump = temp.resolve(mode.jsonName());
            try (DumpWriter writer = new DumpWriter(dump, mode, "en_US", new JsonObject())) {
                assertThrows(IllegalStateException.class,
                        () -> writer.writeBlockTexture("b_0123456789abcdef", new byte[]{0}));
                writer.finish();
            }
            assertFalse(Files.exists(dump.resolve("block_textures.tar")));
        }
    }

    @Test
    void dumpRollsBackOnPublicationFailureAndAbandonment() throws IOException {
        Path occupied = temp.resolve("occupied");
        try (DumpWriter writer = new DumpWriter(occupied, ExportMode.DATA, "en_US", new JsonObject())) {
            writer.write(DumpWriter.Section.FLUIDS, row("registry", "water"));
            Files.createDirectory(occupied);
            Files.writeString(occupied.resolve("sentinel"), "keep");
            assertThrows(FileAlreadyExistsException.class, writer::finish);
            assertFalse(Files.exists(temp.resolve("occupied.tmp")));
        }
        assertEquals("keep", Files.readString(occupied.resolve("sentinel")));
        assertFalse(Files.exists(occupied.resolve("manifest.json")));

        Path abandoned = temp.resolve("abandoned");
        try (DumpWriter writer = new DumpWriter(abandoned, ExportMode.LOCALE, "en_US", new JsonObject())) {
            writer.writeLocale("en_US", row("name", "Steel"));
        }
        assertFalse(Files.exists(abandoned));
        assertFalse(Files.exists(temp.resolve("abandoned.tmp")));
    }

    private static JsonObject row(String name, String value) {
        JsonObject row = new JsonObject();
        row.addProperty(name, value);
        return row;
    }

    private static String ungzip(Path file) throws IOException {
        try (var input = new GZIPInputStream(Files.newInputStream(file))) {
            return new String(input.readAllBytes(), UTF_8);
        }
    }

    private static Map<String, byte[]> readTar(byte[] archive) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        int offset = 0;
        while (archive[offset] != 0) {
            assertEquals("ustar", field(archive, offset + 257, 6));
            assertEquals("00", field(archive, offset + 263, 2));
            assertEquals('0', (char) archive[offset + 156]);
            int checksum = 0;
            for (int i = 0; i < 512; i++) checksum += i >= 148 && i < 156 ? ' ' : archive[offset + i] & 0xff;
            assertEquals(checksum, Integer.parseInt(field(archive, offset + 148, 8), 8));
            String prefix = field(archive, offset + 345, 155);
            String name = (prefix.isEmpty() ? "" : prefix + "/") + field(archive, offset, 100);
            int size = Integer.parseInt(field(archive, offset + 124, 12), 8);
            int start = offset + 512;
            assertNull(entries.put(name, Arrays.copyOfRange(archive, start, start + size)), "Duplicate entry: " + name);
            offset = start + ((size + 511) / 512) * 512;
            assertArrayEquals(new byte[offset - start - size], Arrays.copyOfRange(archive, start + size, offset));
        }
        assertArrayEquals(new byte[1024], Arrays.copyOfRange(archive, offset, archive.length));
        return entries;
    }

    private static String field(byte[] archive, int offset, int width) {
        int end = offset;
        while (end < offset + width && archive[end] != 0) end++;
        return new String(archive, offset, end - offset, US_ASCII).trim();
    }
}
