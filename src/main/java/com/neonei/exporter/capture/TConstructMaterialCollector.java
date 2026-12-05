package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;

import static com.neonei.exporter.capture.CaptureRows.object;
import static com.neonei.exporter.capture.NeiRecipeEnrichment.call;
import static com.neonei.exporter.capture.NeiRecipeEnrichment.field;
import static com.neonei.exporter.capture.NeiRecipeEnrichment.staticField;

final class TConstructMaterialCollector {
    private static final String DOMAIN = "tconstruct_materials";
    private static final String MOD = "TConstruct";

    private record Registry(List<Map.Entry<Integer, Object>> tools, Map<?, ?> bows, Map<?, ?> arrows,
                            Map<Integer, List<ItemStack>> items) {}

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        Registry registry = session.game(rows -> rows.attempt(DOMAIN, MOD, -1, "registry",
                () -> registry(localeOnly, rows), null));
        if (registry == null) return;
        session.batches(DOMAIN, registry.tools().size(), localeOnly ? 128 : 24, (index, rows) -> {
            var entry = registry.tools().get(index);
            int id = entry.getKey();
            capture(id, entry.getValue(), index, localeOnly, rows, () -> registry.bows().get(id),
                    () -> registry.arrows().get(id), () -> registry.items().get(id));
        });
    }

    private static Registry registry(boolean localeOnly, CaptureRows rows) throws Exception {
        Class<?> registry = Class.forName("tconstruct.library.TConstructRegistry");
        List<Map.Entry<Integer, Object>> tools = orderedMaterials((Map<?, ?>) staticField(registry, "toolMaterials"));
        if (localeOnly) return new Registry(tools, Map.of(), Map.of(), Map.of());
        Map<?, ?> bows = rows.attempt(DOMAIN, MOD, -1, "bow_materials",
                () -> new HashMap<>((Map<?, ?>) staticField(registry, "bowMaterials")), Map.of());
        Map<?, ?> arrows = rows.attempt(DOMAIN, MOD, -1, "arrow_materials",
                () -> new HashMap<>((Map<?, ?>) staticField(registry, "arrowMaterials")), Map.of());
        Map<Integer, List<ItemStack>> items = rows.attempt(DOMAIN, MOD, -1, "pattern_builder", () -> links(
                staticField(Class.forName("tconstruct.library.crafting.PatternBuilder"), "instance"), rows), Map.of());
        return new Registry(tools, bows, arrows, items);
    }

    static List<Map.Entry<Integer, Object>> orderedMaterials(Map<?, ?> materials) {
        Map<Integer, Object> sorted = new TreeMap<>();
        for (var entry : materials.entrySet()) {
            if (entry.getKey() instanceof Integer id && entry.getValue() != null) sorted.put(id, entry.getValue());
        }
        return new ArrayList<>(sorted.entrySet());
    }

    static Map<Integer, List<ItemStack>> links(Object pattern, CaptureRows rows) throws Exception {
        Map<Integer, List<ItemStack>> result = new HashMap<>();
        if (!(field(pattern, "materialSets") instanceof Map<?, ?> sets)) return result;
        Map<Object, Integer> ids = new HashMap<>();
        for (var entry : sets.entrySet()) {
            rows.attempt(DOMAIN, MOD, -1, "material_set", () -> {
                Object set = entry.getValue();
                if (field(set, "materialID") instanceof Integer id) {
                    ids.put(entry.getKey(), id);
                    addStack(result, id, field(set, "shard"));
                    addStack(result, id, field(set, "rod"));
                }
                return null;
            }, null);
        }
        if (field(pattern, "materials") instanceof List<?> keys) for (Object key : keys) {
            rows.attempt(DOMAIN, MOD, -1, "material_item", () -> {
                Integer id = ids.get(field(key, "key"));
                if (id != null && field(key, "item") instanceof Item item && field(key, "damage") instanceof Number meta)
                    addStack(result, id, new ItemStack(item, 1, meta.intValue()));
                return null;
            }, null);
        }
        return result;
    }

    private static void addStack(Map<Integer, List<ItemStack>> items, int id, Object value) {
        if (value instanceof ItemStack stack) items.computeIfAbsent(id, unused -> new ArrayList<>()).add(stack.copy());
    }

    static void capture(int materialId, Object tool, int index, boolean localeOnly, CaptureRows rows,
                        Callable<Object> bow, Callable<Object> arrow, Callable<List<ItemStack>> items) throws Exception {
        String id = Integer.toString(materialId);
        String ability = rows.attempt(DOMAIN, id, index, "ability", () -> (String) call(tool, "ability"), null);
        JsonArray tooltip = new JsonArray();
        if (ability != null && !ability.trim().isEmpty()) tooltip.add(new JsonPrimitive(ability));
        DomainRows.capture(rows, DOMAIN, id, index, localeOnly, tooltip, () -> (String) call(tool, "localizedName"),
                name -> record(id, name, ability, tool, bow.call(), arrow.call(), items.call(), index, rows));
    }

    private static JsonObject record(String id, String name, String ability, Object tool, Object bow, Object arrow,
                                     List<ItemStack> items, int index, CaptureRows rows) throws Exception {
        Set<String> links = new TreeSet<>();
        if (items != null) for (ItemStack item : items) {
            rows.attempt(DOMAIN, id, index, "linked_item", () -> DomainRows.link(links, item), null);
        }
        int color = ((Number) call(tool, "primaryColor")).intValue();
        Object internalName = call(tool, "name");
        JsonObject data = object("name", internalName, "localizedName", name, "durability", call(tool, "durability"),
                "toolSpeed", call(tool, "toolSpeed"), "attack", call(tool, "attack"),
                "harvestLevel", call(tool, "harvestLevel"), "handleDurability", call(tool, "handleDurability"),
                "reinforced", call(tool, "reinforced"), "shoddy", call(tool, "shoddy"), "style", call(tool, "style"),
                "primaryColor", color, "primaryColorHex", DomainRows.color(color), "ability", ability,
                "items", DomainRows.strings(links));
        if (bow != null) data.add("bow", object("drawspeed", field(bow, "drawspeed"),
                "flightSpeedMax", field(bow, "flightSpeedMax"), "durability", field(bow, "durability")));
        if (arrow != null) data.add("arrow", object("mass", field(arrow, "mass"), "breakChance", field(arrow, "breakChance"),
                "accuracy", field(arrow, "accuracy")));
        return DomainRows.record(DOMAIN, id, name, id + " " + name + " " + internalName + " " + links, links, data);
    }
}
