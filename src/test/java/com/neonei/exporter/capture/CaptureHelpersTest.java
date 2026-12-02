package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportMode;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class CaptureHelpersTest {
    @Test
    void localeCallbacksCannotMutateTheSuppliedStack() throws Exception {
        List<ItemStack> inspected = new ArrayList<>();
        Item item = new Item() {
            @Override
            public String getItemStackDisplayName(ItemStack stack) {
                inspected.add(stack);
                if (stack.getTagCompound() == null) stack.setTagCompound(new NBTTagCompound());
                stack.getTagCompound().setString("callback", "mutated");
                return "Mutating item";
            }
        };
        for (boolean withTag : List.of(false, true)) {
            ItemStack original = new ItemStack(item);
            if (withTag) {
                original.setTagCompound(new NBTTagCompound());
                original.getTagCompound().setString("original", "preserved");
            }
            var ref = new StackSerializer.ItemRef("test:mutating@0", "test:mutating", 0, null);
            StackSerializer.itemLocale(ref, original, 0, new CaptureRows("en_US"));
            assertNotSame(original, inspected.get(inspected.size() - 1));
            if (withTag) {
                assertEquals("preserved", original.getTagCompound().getString("original"));
                assertFalse(original.getTagCompound().hasKey("callback"));
            } else {
                assertNull(original.getTagCompound());
            }
        }
        assertEquals(2, inspected.size());
    }

    @Test
    void gtVoltageUsesInclusiveTierCeilings() {
        long[] voltages = {0, 8, 9, 30, 32, 33, 120, 480, 1920, 8192, 32768, 131072, 524288,
                524289, 8388608, 33554432, 134217728, 536870912, Long.MAX_VALUE, -30};
        String[] tiers = {"ULV", "ULV", "LV", "LV", "LV", "MV", "MV", "HV", "EV", "IV", "LuV", "ZPM",
                "UV", "UHV", "UEV", "UIV", "UMV", "UXV", "MAX", "LV"};
        for (int i = 0; i < voltages.length; i++) {
            assertEquals(tiers[i], RecipeRow.voltageTier(voltages[i]), "voltage " + voltages[i]);
        }
    }

    @Test
    void colorClampsEachChannel() {
        assertEquals("#007FFF", GtDomainCollector.colorHex(-12, 127, 700));
        assertEquals("#010AFF", GtDomainCollector.colorHex(1, 10, 255));
    }

    @Test
    void nativeRecipeMatchesTheWireExample() {
        RecipeRow row = new RecipeRow("gt.recipe.assembler", 42, "gt5u");
        row.power(200, 30);
        JsonArray choices = new JsonArray();
        choices.add(RecipeRow.choice("gregtech:gt.metaitem.01@11035", 2, 10000, "exact"));
        row.input(0, "item", choices);
        row.output(0, "item", "gregtech:gt.metaitem.01@17035", 1, 10000, "result");
        row.properties.addProperty("circuit", 1);
        row.properties.addProperty("cleanroom", true);
        row.notes.add(new JsonPrimitive("Requires Cleanroom"));
        assertEquals(new JsonParser().parse("""
                {
                  "category": "gt.recipe.assembler", "order": 42, "adapter": "gt5u",
                  "inputs": [{"slot": 0, "kind": "item", "choices": [{
                    "key": "gregtech:gt.metaitem.01@11035", "amount": 2,
                    "consume": "consume", "chance": 10000, "match": "exact", "returns": []
                  }]}],
                  "outputs": [{"slot": 0, "kind": "item", "key": "gregtech:gt.metaitem.01@17035",
                    "amount": 1, "min": 1, "max": 1, "chance": 10000, "role": "result"}],
                  "grid": null, "durationTicks": 200, "euPerTick": 30, "voltageTier": "LV",
                  "properties": {"circuit": 1, "cleanroom": true}, "notes": ["Requires Cleanroom"]
                }
                """), row.json());
    }

    @Test
    void craftingGridKeepsHolesAndNonGtPowerIsNull() {
        RecipeRow row = new RecipeRow("crafting.shaped", 0, "vanilla_crafting");
        row.grid(true, new Integer[]{0, null, 2, null, null, null, null, null, null});
        assertEquals(new JsonParser().parse("""
                {"width":3,"height":3,"shaped":true,"cells":[0,null,2,null,null,null,null,null,null]}
                """), row.json().get("grid"));
        assertTrue(row.json().get("durationTicks").isJsonNull());
        assertTrue(row.json().get("euPerTick").isJsonNull());
        assertTrue(row.json().get("voltageTier").isJsonNull());
        assertEquals("keep", RecipeRow.choice("a", 0, 10000, "exact").get("consume").getAsString());
        assertEquals("keep", RecipeRow.choice("a", 1, -1, "exact").get("consume").getAsString());
        assertEquals("chance", RecipeRow.choice("a", 1, 2500, "exact").get("consume").getAsString());
        assertEquals(10000, RecipeRow.choice("a", 1, 20000, "exact").get("chance").getAsInt());
    }

    @Test
    void throwingAdapterWritesADiagnosticAndFollowingAdapterRuns(@TempDir Path dir) throws Exception {
        List<String> completed = new ArrayList<>();
        List<Callable<Void>> adapters = List.of(
                () -> { throw new NoSuchMethodError("broken handler"); },
                () -> { completed.add("next"); return null; });
        Path output = dir.resolve("export");
        try (DumpWriter writer = new DumpWriter(output, ExportMode.DATA, "en_US", new JsonObject())) {
            CaptureRows rows = new CaptureRows("en_US");
            for (Callable<Void> adapter : adapters) {
                RecipeCollector.AdapterIsolation.run(adapter, failure ->
                        rows.warn("recipes", "stub", 0, "adapter_failure", CaptureRows.describe(failure)));
            }
            rows.flush(writer);
            assertEquals(List.of("next"), completed);
            assertEquals(1, writer.diagnosticsCount());
            writer.finish();
        }
        assertEquals(new JsonParser().parse("""
                {"stage":"recipes","severity":"warn","handler":"stub","index":0,
                 "code":"adapter_failure","message":"NoSuchMethodError: broken handler"}
                """), new JsonParser().parse(Files.readString(output.resolve("diagnostics.jsonl"))));
    }

    @Test
    void adapterIsolationPropagatesCancellationAndWriteFailures() {
        CaptureRows.FailureSink unexpected = failure -> fail("Unexpected mod diagnostic", failure);
        assertThrows(CancellationException.class, () -> RecipeCollector.AdapterIsolation.run(
                () -> { throw new CancellationException(); }, unexpected));
        assertThrows(IOException.class, () -> RecipeCollector.AdapterIsolation.run(
                () -> { throw new IOException("disk"); }, unexpected));
    }

    @Test
    void cleanLocaleDumpContainsOnlyLocaleAndManifest(@TempDir Path dir) throws Exception {
        Path output = dir.resolve("locale");
        try (DumpWriter writer = new DumpWriter(output, ExportMode.LOCALE, "en_US", new JsonObject())) {
            CaptureRows rows = new CaptureRows("en_US");
            rows.locale("category", "smelting", "Smelting", new JsonArray());
            rows.flush(writer);
            writer.finish();
        }
        try (var paths = Files.walk(output)) {
            assertEquals(List.of("locales/en_US.jsonl.gz", "manifest.json"), paths.filter(Files::isRegularFile)
                    .map(output::relativize).map(path -> path.toString().replace('\\', '/')).sorted().toList());
        }
    }
}
