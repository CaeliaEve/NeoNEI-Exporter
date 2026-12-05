package com.neonei.exporter.capture;

import codechicken.nei.item.ItemFluidDisplay;
import com.google.gson.JsonNull;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.oredict.OreDictionary;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HiddenItemCollectorTest {
    @BeforeAll static void bootstrap() throws Exception {
        P1BRecipeAdapterTest.bootstrapVanillaRegistries();
    }

    @Test void fluidDisplaysStayOutOfVisibleAndHiddenItemsWhileFilledBucketsRemainItems() {
        var bucket = new ItemStack(Items.water_bucket);
        var bucketRef = StackSerializer.item(bucket);
        assertEquals(bucketRef, StackSerializer.catalogItemIdentity(bucket));

        var previous = ItemFluidDisplay.INSTANCE;
        try {
            new ItemFluidDisplay();
            var display = ItemFluidDisplay.createStack(FluidRegistry.WATER, 750);
            assertNull(StackSerializer.catalogItemIdentity(display));
            var hidden = new HiddenItemCollector(Set.of());
            // A non-proxy reference isolates detection by item type.
            hidden.recordExact(bucketRef, display);
            hidden.recordReferenced(bucketRef, display);
            assertTrue(hidden.entries().isEmpty());

            hidden.recordReferenced(bucketRef, bucket);
            assertEquals(bucketRef, hidden.entries().get(0).emitRef());
        } finally {
            ItemFluidDisplay.INSTANCE = previous;
        }
    }

    @Test void hiddenDiscoveryAlsoRejectsTheFluidDisplayRegistryName() {
        var stack = new ItemStack(new Item());
        var ref = new StackSerializer.ItemRef("NotEnoughItems:neiFluidDisplay@0", "NotEnoughItems:neiFluidDisplay",
                0, JsonNull.INSTANCE);
        var hidden = new HiddenItemCollector(Set.of());
        hidden.recordExact(ref, stack);
        hidden.recordReferenced(ref, stack);
        assertTrue(hidden.entries().isEmpty());
    }

    @Test void exactCatalystsKeepTheirNbtKeysAlongsideOneBaseReference() {
        ItemStack first = tagged(Items.coal, 0, "first");
        ItemStack second = tagged(Items.coal, 0, "second");
        var firstRef = StackSerializer.item(first);
        var secondRef = StackSerializer.item(second);
        var hidden = new HiddenItemCollector(Set.of());
        hidden.recordReferenced(firstRef, first);
        hidden.recordReferenced(secondRef, second);
        hidden.recordExact(secondRef, second);
        hidden.recordExact(secondRef, second);

        var entries = hidden.entries();
        assertEquals(List.of("minecraft:coal@0", secondRef.key()),
                entries.stream().map(entry -> entry.emitRef().key()).toList());
        assertTrue(entries.get(0).emitRef().nbt().isJsonNull());
        assertEquals(secondRef.nbt(), entries.get(1).emitRef().nbt());
        first.getTagCompound().setString("variant", "changed");
        assertEquals("first", entries.get(0).renderStack().getTagCompound().getString("variant"));
        assertEquals("second", entries.get(1).renderStack().getTagCompound().getString("variant"));
        assertEquals(7, first.stackSize);
        assertEquals(1, entries.get(0).renderStack().stackSize);
    }

    @Test void referencesSkipWildcardDamageAndVisibleKeysButCatalystsCanBeExact() {
        ItemStack exact = tagged(Items.diamond, 0, "exact");
        var exactRef = StackSerializer.item(exact);
        var hidden = new HiddenItemCollector(Set.of("minecraft:coal@0", "minecraft:iron_pickaxe@0", exactRef.key()));
        ItemStack wildcard = new ItemStack(Items.stick, 1, OreDictionary.WILDCARD_VALUE);
        ItemStack worn = new ItemStack(Items.iron_pickaxe, 1, 12);
        ItemStack visibleBase = tagged(Items.coal, 0, "tagged");
        for (ItemStack stack : List.of(exact, wildcard, worn, visibleBase))
            hidden.recordReferenced(StackSerializer.item(stack), stack);
        hidden.recordExact(exactRef, exact);
        assertTrue(hidden.entries().isEmpty());

        hidden.recordExact(StackSerializer.item(worn), worn);
        hidden.recordExact(StackSerializer.item(visibleBase), visibleBase);
        assertEquals(List.of("minecraft:iron_pickaxe@12", StackSerializer.item(visibleBase).key()),
                hidden.entries().stream().map(entry -> entry.emitRef().key()).toList());
    }

    @Test void hiddenRowsOmitGroupsAndOresAndOnlyEmitTrueGlint() throws Exception {
        var ref = StackSerializer.item(new ItemStack(Items.coal));
        var glint = new ItemStack(new Item() {
            @Override public boolean hasEffect(ItemStack stack, int pass) {
                stack.stackSize = 42;
                return pass == 0;
            }
        });
        var rows = new CaptureRows("en_US");
        var hidden = StackSerializer.hiddenItemRow(ref, glint, 1_000_000, rows);
        assertTrue(hidden.get("hidden").getAsBoolean());
        assertTrue(hidden.get("hasEffect").getAsBoolean());
        assertTrue(hidden.get("groupKey").isJsonNull());
        assertEquals(0, hidden.getAsJsonArray("ores").size());
        assertEquals(1, glint.stackSize);

        var visible = StackSerializer.itemRow(ref, new ItemStack(Items.coal), 0, "group", rows);
        assertFalse(visible.has("hidden"));
        assertFalse(visible.has("hasEffect"));
        assertEquals("group", visible.get("groupKey").getAsString());
    }

    @Test void observerScopesRestoreAfterFailureAndIdentityLookupsDoNotReport() throws Exception {
        ItemStack stack = tagged(Items.coal, 0, "variant");
        var expected = StackSerializer.item(stack);
        List<StackSerializer.ItemRef> seen = new ArrayList<>();
        try (var outer = StackSerializer.observe((ref, original) -> seen.add(ref))) {
            assertEquals(expected, StackSerializer.itemIdentity(stack));
            assertTrue(seen.isEmpty());
            try (var inner = StackSerializer.observe((ref, original) -> { throw new IllegalStateException(); })) {
                assertEquals(expected, StackSerializer.item(stack));
            }
            assertEquals(expected, StackSerializer.item(stack));
        }
        assertEquals(expected, StackSerializer.item(stack));
        assertEquals(List.of(expected), seen);
    }

    private static ItemStack tagged(Item item, int meta, String value) {
        var stack = new ItemStack(item, 7, meta);
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setString("variant", value);
        return stack;
    }
}
