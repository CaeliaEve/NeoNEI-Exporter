package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraftforge.fluids.FluidStack;

import static com.neonei.exporter.capture.CaptureRows.object;

/** The wire projection shared by recipe adapters. */
final class RecipeRow {
    private static final String[] TIERS = {
            "ULV", "LV", "MV", "HV", "EV", "IV", "LuV", "ZPM", "UV", "UHV", "UEV", "UIV", "UMV", "UXV", "MAX"
    };

    private final JsonObject json;
    private final JsonArray inputs = new JsonArray();
    private final JsonArray outputs = new JsonArray();
    final JsonObject properties = new JsonObject();
    final JsonArray notes = new JsonArray();

    RecipeRow(String category, int order, String adapter) {
        json = object("category", category, "order", order, "adapter", adapter, "inputs", inputs,
                "outputs", outputs, "grid", null, "durationTicks", null, "euPerTick", null, "voltageTier", null,
                "properties", properties, "notes", notes);
    }

    JsonObject json() { return json; }

    void power(int duration, int eut) {
        duration(duration);
        json.addProperty("euPerTick", eut);
        json.addProperty("voltageTier", voltageTier(eut));
    }

    void duration(long ticks) { json.addProperty("durationTicks", ticks); }

    private static int nextSlot(JsonArray side) {
        int slot = 0;
        for (var entry : side) slot = Math.max(slot, entry.getAsJsonObject().get("slot").getAsInt() + 1);
        return slot;
    }

    void fluidInput(Iterable<FluidStack> alternatives) {
        JsonArray choices = new JsonArray();
        for (FluidStack fluid : alternatives) {
            if (fluid == null || fluid.amount <= 0) continue;
            FluidStack safe = fluid.copy();
            choices.add(choice(StackSerializer.fluid(safe).key(), safe.amount, 10000, "fluid"));
        }
        input(nextSlot(inputs), "fluid", choices);
    }

    void fluidOutput(FluidStack fluid) {
        if (fluid == null || fluid.amount <= 0) return;
        FluidStack safe = fluid.copy();
        output(nextSlot(outputs), "fluid", StackSerializer.fluid(safe).key(), safe.amount, 10000, "result");
    }

    void outputChances(float[] fractions) {
        for (var entry : outputs) {
            var output = entry.getAsJsonObject();
            int slot = output.get("slot").getAsInt();
            if (slot < fractions.length && Float.isFinite(fractions[slot]))
                output.addProperty("chance", chance(Math.round(fractions[slot] * 10000)));
        }
    }

    void grid(boolean shaped, Integer[] slots) {
        grid(3, 3, shaped, slots);
    }

    void grid(int width, int height, boolean shaped, Integer[] slots) {
        if (slots.length != RecipeGrid.cellCount(width, height))
            throw new IllegalArgumentException("Crafting grid cell count does not match its dimensions");
        JsonArray cells = new JsonArray();
        for (Integer slot : slots) cells.add(slot == null ? null : new JsonPrimitive(slot));
        json.add("grid", object("width", width, "height", height, "shaped", shaped, "cells", cells));
    }

    void input(int slot, String kind, JsonArray choices) {
        if (choices.size() > 0) inputs.add(object("slot", slot, "kind", kind, "choices", choices));
    }

    void keepInput(int slot) {
        for (var entry : inputs) {
            var input = entry.getAsJsonObject();
            if (input.get("slot").getAsInt() != slot) continue;
            for (var choice : input.getAsJsonArray("choices")) {
                var value = choice.getAsJsonObject();
                value.addProperty("consume", "keep");
                if (value.get("amount").getAsLong() == 0) value.addProperty("amount", 1);
            }
        }
    }

    static JsonObject choice(String key, long amount, int nativeChance, String match) {
        int chance = chance(nativeChance);
        String consume = amount == 0 || chance == 0 ? "keep" : chance < 10000 ? "chance" : "consume";
        return object("key", key, "amount", amount, "consume", consume, "chance", chance, "match", match,
                "returns", new JsonArray());
    }

    void output(int slot, String kind, String key, long amount, int nativeChance, String role) {
        outputs.add(object("slot", slot, "kind", kind, "key", key, "amount", amount, "min", amount, "max", amount,
                "chance", chance(nativeChance), "role", role));
    }

    static int chance(int value) { return Math.max(0, Math.min(10000, value)); }

    static String voltageTier(long eut) {
        long voltage = eut == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(eut);
        long threshold = 8;
        int tier = 0;
        while (voltage > threshold && tier < TIERS.length - 1) {
            tier++;
            threshold *= 4;
        }
        return TIERS[tier];
    }
}
