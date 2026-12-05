package com.neonei.exporter.capture;

import codechicken.nei.CollapsibleItems;
import codechicken.nei.ItemList;
import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import com.neonei.exporter.job.ExportMode;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.neonei.exporter.capture.CaptureRows.object;
import static com.neonei.exporter.io.DumpWriter.Section.*;

final class ItemFluidCollector {
    record IconTarget<T>(String iconKey, T value, T fallback, String catalogKey) {
        IconTarget(String iconKey, T value, T fallback) { this(iconKey, value, fallback, null); }
        IconTarget(String iconKey, T value) { this(iconKey, value, null); }
    }

    record CapturedCatalog(List<IconTarget<ItemStack>> items, List<IconTarget<Fluid>> fluids, Set<String> indexedKeys) {
        CapturedCatalog() { this(new ArrayList<>(), new ArrayList<>(), new HashSet<>()); }
    }

    CapturedCatalog collect(CaptureSession session) throws Exception {
        ExportMode mode = session.ctx.mode();
        boolean data = mode == ExportMode.DATA || mode == ExportMode.ALL;
        boolean icons = mode == ExportMode.ICONS || mode == ExportMode.ALL;
        boolean locale = mode != ExportMode.ICONS;
        CapturedCatalog catalog = new CapturedCatalog();
        List<ItemStack> items = session.game(rows -> new ArrayList<>(ItemList.items));
        List<String> groupKeys = data ? session.game(rows -> rows.attempt("groups", "NEI", -1, "group_definitions",
                ItemFluidCollector::groupKeys, Collections.emptyList())) : Collections.emptyList();
        Map<Integer, Group> groups = new LinkedHashMap<>();
        session.batches("items", items.size(), 256, (index, rows) -> {
            ItemStack stack = items.get(index);
            var ref = rows.attempt("items", "NEI", index, "item_identity",
                    () -> StackSerializer.catalogItemIdentity(stack), null);
            if (ref == null) return;
            catalog.indexedKeys().add(ref.key());
            // Mod property/name/tooltip callbacks may attach NBT to their argument.
            ItemStack safe = locale ? rows.attempt("items", ref.key(), index, "copy_stack", stack::copy, null) : null;
            if (data && safe != null) {
                Group group = groupKeys.isEmpty() ? null : rows.attempt("groups", ref.key(), index, "group_membership",
                        () -> group(stack, groupKeys, groups), null);
                rows.row(ITEMS, StackSerializer.itemRow(ref, safe, index, group == null ? null : group.key, rows));
                if (group != null) group.add(ref.key());
            }
            if (locale && safe != null) StackSerializer.itemLocale(ref, safe, index, rows);
            if (icons || (data && safe != null)) {
                ItemStack copy = rows.attempt("icons", ref.key(), index, "copy_stack", stack::copy, null);
                if (copy != null) {
                    copy.stackSize = 1;
                    catalog.items().add(new IconTarget<>(ref.iconKey(), copy, null, ref.key()));
                }
            }
        });
        if (data) session.game(rows -> {
            for (Group group : groups.values()) rows.row(GROUPS, object("key", group.key, "order", group.order,
                    "representative", group.representative, "members", group.members));
            return null;
        });

        List<Fluid> fluids = session.game(rows -> new ArrayList<>(FluidRegistry.getRegisteredFluids().values()));
        session.batches("fluids", fluids.size(), 128, (index, rows) -> {
            Fluid fluid = fluids.get(index);
            FluidStack stack = rows.attempt("fluids", "Forge", index, "fluid_stack", () -> new FluidStack(fluid, 1000), null);
            if (stack == null) return;
            var ref = rows.attempt("fluids", "Forge", index, "fluid_identity", () -> StackSerializer.fluid(stack), null);
            if (ref == null) return;
            if (data) {
                var row = rows.attempt("fluids", ref.key(), index, "fluid_properties",
                        () -> StackSerializer.fluidRow(ref, fluid), null);
                if (row != null) rows.row(FLUIDS, row);
            }
            if (locale) StackSerializer.fluidLocale(ref, stack, index, rows);
            if (icons) catalog.fluids().add(new IconTarget<>(ref.iconKey(), fluid));
        });
        if (data) collectOres(session);
        return catalog;
    }

    private static void collectOres(CaptureSession session) throws Exception {
        String[] names = session.game(rows -> OreDictionary.getOreNames());
        session.batches("ore_dict", names.length, 128, (index, rows) -> {
            String name = names[index];
            List<ItemStack> stacks = rows.attempt("ore_dict", name, index, "ore_members",
                    () -> new ArrayList<>(OreDictionary.getOres(name, false)), Collections.emptyList());
            JsonArray members = new JsonArray();
            for (int member = 0; member < stacks.size(); member++) {
                session.ctx.checkCancelled();
                ItemStack stack = stacks.get(member);
                var ref = rows.attempt("ore_dict", name, member, "ore_member",
                        () -> StackSerializer.catalogItemIdentity(stack), null);
                if (ref != null) members.add(new JsonPrimitive(ref.key()));
            }
            rows.row(ORE_DICT, object("ore", name, "members", members));
        });
    }

    // The public index lookup uses the original stacks placed in NEI's group cache.
    private static List<String> groupKeys() throws ReflectiveOperationException {
        if (CollapsibleItems.isEmpty()) return Collections.emptyList();
        Field groups = CollapsibleItems.class.getDeclaredField("groups");
        groups.setAccessible(true);
        List<String> keys = new ArrayList<>();
        for (Object group : (List<?>) groups.get(null)) {
            Field guid = group.getClass().getField("guid");
            guid.setAccessible(true);
            String id = (String) guid.get(group);
            keys.add(id == null || id.isEmpty() ? "nei.group." + keys.size() : id);
        }
        return keys;
    }

    private static Group group(ItemStack stack, List<String> keys, Map<Integer, Group> groups) {
        int order = CollapsibleItems.getGroupIndex(stack);
        if (order < 0) return null;
        return groups.computeIfAbsent(order, i -> new Group(keys.get(i), i));
    }

    private static final class Group {
        final String key;
        final int order;
        final JsonArray members = new JsonArray();
        String representative;

        Group(String key, int order) {
            this.key = key;
            this.order = order;
        }

        void add(String itemKey) {
            if (representative == null) representative = itemKey;
            members.add(new JsonPrimitive(itemKey));
        }
    }
}
