package com.neonei.exporter.capture;

import com.google.gson.JsonNull;
import com.neonei.exporter.io.EntityKey;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.neonei.exporter.io.DumpWriter.Section.ITEMS;

final class HiddenItemCollector {
    static final int MAX_HIDDEN = 25_000;

    record Entry(StackSerializer.ItemRef emitRef, ItemStack renderStack) {}

    private final Set<String> knownKeys;
    private final Map<String, Entry> discovered = new LinkedHashMap<>();

    HiddenItemCollector(Set<String> knownKeys) {
        this.knownKeys = knownKeys;
    }

    void recordExact(StackSerializer.ItemRef ref, ItemStack stack) {
        if (!canDiscover(ref, stack) || discovered.containsKey(ref.key())) return;
        ItemStack copy = safeCopy(stack);
        if (copy != null) discovered.put(ref.key(), new Entry(ref, copy));
    }

    void recordReferenced(StackSerializer.ItemRef ref, ItemStack stack) {
        if (ref.meta() == OreDictionary.WILDCARD_VALUE || !canDiscover(ref, stack)) return;
        String baseKey = EntityKey.itemKey(ref.registry(), ref.meta(), null);
        if (knownKeys.contains(baseKey) || discovered.containsKey(baseKey)) return;
        if (ref.meta() > 0 && knownKeys.contains(EntityKey.itemKey(ref.registry(), 0, null))
                && isDamageable(stack)) return;

        ItemStack copy = safeCopy(stack);
        if (copy == null) return;
        var baseRef = baseKey.equals(ref.key()) ? ref
                : new StackSerializer.ItemRef(baseKey, ref.registry(), ref.meta(), JsonNull.INSTANCE);
        discovered.put(baseKey, new Entry(baseRef, copy));
    }

    private boolean canDiscover(StackSerializer.ItemRef ref, ItemStack stack) {
        return stack != null && discovered.size() < MAX_HIDDEN && !knownKeys.contains(ref.key())
                && !StackSerializer.isNeiFluidDisplay(stack, ref.registry());
    }

    List<Entry> entries() {
        return new ArrayList<>(discovered.values());
    }

    void flush(CaptureSession session, ItemFluidCollector.CapturedCatalog catalog,
               boolean data, boolean locale, boolean icons) throws Exception {
        List<Entry> entries = entries();
        Set<String> iconKeys = new HashSet<>();
        if (icons) for (var target : catalog.items()) iconKeys.add(target.iconKey());
        session.batches("hidden_items", entries.size(), 256, (index, rows) -> {
            Entry entry = entries.get(index);
            var ref = entry.emitRef();
            if (data) {
                ItemStack safe = safeCopy(entry.renderStack());
                if (safe != null) rows.row(ITEMS, StackSerializer.hiddenItemRow(ref, safe, 1_000_000 + index, rows));
            }
            if (locale) StackSerializer.itemLocale(ref, entry.renderStack(), index, rows);
            if (icons && iconKeys.add(ref.iconKey())) {
                ItemStack copy = safeCopy(entry.renderStack());
                if (copy != null) catalog.items().add(new ItemFluidCollector.IconTarget<>(
                        ref.iconKey(), copy, null, ref.key()));
            }
        });
    }

    private static ItemStack safeCopy(ItemStack stack) {
        try {
            ItemStack copy = stack.copy();
            copy.stackSize = 1;
            return copy;
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static boolean isDamageable(ItemStack stack) {
        try {
            return stack.copy().isItemStackDamageable();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }
}
