package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.item.ItemStack;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Function;

import static com.neonei.exporter.capture.CaptureRows.object;

/** Small, deterministic wire helpers shared by optional domain collectors. */
final class DomainRows {
    static void locale(CaptureRows rows, String domain, String id, String name, JsonArray tooltip) {
        rows.locale("domain", domain + ":" + id, name == null || name.isEmpty() ? id : name, tooltip);
    }

    static void emit(CaptureRows rows, JsonObject row, JsonArray tooltip) {
        String domain = row.get("domain").getAsString();
        rows.domain(domain, row);
        locale(rows, domain, row.get("id").getAsString(), row.get("name").getAsString(), tooltip);
    }

    /** Keep the same locale key even if optional full-record metadata fails. */
    static void capture(CaptureRows rows, String domain, String id, int index, boolean localeOnly,
                        Callable<String> localize, CallableRecord build) throws Exception {
        capture(rows, domain, id, index, localeOnly, new JsonArray(), localize, build);
    }

    static void capture(CaptureRows rows, String domain, String id, int index, boolean localeOnly, JsonArray tooltip,
                        Callable<String> localize, CallableRecord build) throws Exception {
        String name = rows.attempt(domain, id, index, "localized_name", localize, id);
        JsonObject row = localeOnly ? null
                : rows.attempt(domain, id, index, "domain_record", () -> build.withName(name), null);
        if (row == null) locale(rows, domain, id, name, tooltip);
        else emit(rows, row, tooltip);
    }

    @FunctionalInterface
    interface CallableRecord {
        JsonObject withName(String name) throws Exception;
    }

    static JsonObject record(String domain, String id, String name, String search, Set<String> links, JsonObject data) {
        return object("domain", domain, "id", id, "name", name == null || name.isEmpty() ? id : name,
                "searchText", search, "linkedItems", strings(links), "data", data);
    }

    static JsonArray strings(Collection<String> values) {
        JsonArray result = new JsonArray();
        if (values != null) for (String value : values) if (value != null) result.add(new JsonPrimitive(value));
        return result;
    }

    static JsonArray strings(String[] values) {
        return strings(values == null ? null : java.util.Arrays.asList(values));
    }

    static String link(Set<String> links, ItemStack stack) {
        return link(links, stack, safe -> StackSerializer.item(safe).key());
    }

    static String link(Set<String> links, ItemStack stack, Function<ItemStack, String> serialize) {
        if (stack == null) return null;
        String key = serialize.apply(stack.copy());
        links.add(key);
        return key;
    }

    static String color(int rgb) { return String.format(Locale.ROOT, "#%06X", rgb & 0xFFFFFF); }

    static String unique(String id, Map<String, Integer> occurrences) {
        int count = occurrences.merge(id, 1, Integer::sum);
        return count == 1 ? id : id + "#" + count;
    }
}
