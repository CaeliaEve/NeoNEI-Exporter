package com.neonei.exporter.io;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

import java.util.TreeMap;

final class JsonText {
    private JsonText() {}

    static String canonical(JsonElement json) {
        StringBuilder text = new StringBuilder();
        appendCanonical(text, json);
        return escapeUnpairedSurrogates(text.toString());
    }

    private static void appendCanonical(StringBuilder text, JsonElement json) {
        if (json.isJsonObject()) {
            var sorted = new TreeMap<String, JsonElement>();
            json.getAsJsonObject().entrySet().forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
            text.append('{');
            boolean first = true;
            for (var entry : sorted.entrySet()) {
                if (!first) text.append(',');
                first = false;
                text.append(new JsonPrimitive(entry.getKey())).append(':');
                appendCanonical(text, entry.getValue());
            }
            text.append('}');
        } else if (json.isJsonArray()) {
            text.append('[');
            boolean first = true;
            for (JsonElement element : json.getAsJsonArray()) {
                if (!first) text.append(',');
                first = false;
                appendCanonical(text, element);
            }
            text.append(']');
        } else {
            text.append(json);
        }
    }

    // Modified UTF-8 in NBT can represent a lone surrogate; plain UTF-8 cannot.
    static String escapeUnpairedSurrogates(String text) {
        StringBuilder escaped = null;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (!Character.isSurrogate(ch)) continue;
            if (Character.isHighSurrogate(ch) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                i++;
                continue;
            }
            if (escaped == null) escaped = new StringBuilder(text.length() + 5);
            escaped.append(text, start, i).append("\\u").append(Integer.toHexString(ch));
            start = i + 1;
        }
        return escaped == null ? text : escaped.append(text, start, text.length()).toString();
    }
}
