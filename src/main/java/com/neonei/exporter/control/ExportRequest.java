package com.neonei.exporter.control;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.neonei.exporter.job.ExportMode;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

record ExportRequest(ExportMode mode, List<String> handlers) {
    static ExportRequest parse(byte[] body) throws IOException {
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        validateStringEscapes(text);
        try (JsonReader json = new JsonReader(new StringReader(text))) {
            ExportMode mode = null;
            List<String> selected = null;
            json.beginObject();
            while (json.hasNext()) {
                switch (json.nextName()) {
                    case "mode" -> {
                        if (mode != null || json.peek() != JsonToken.STRING) throw new IllegalArgumentException();
                        mode = ExportMode.parse(json.nextString());
                    }
                    case "handlers" -> {
                        if (selected != null) throw new IllegalArgumentException();
                        selected = new ArrayList<>();
                        json.beginArray();
                        while (json.hasNext()) {
                            if (json.peek() != JsonToken.STRING) throw new IllegalArgumentException();
                            String handler = json.nextString();
                            if (handler.trim().isEmpty()) throw new IllegalArgumentException();
                            selected.add(handler);
                        }
                        json.endArray();
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
            json.endObject();
            if (mode == null || json.peek() != JsonToken.END_DOCUMENT) throw new IllegalArgumentException();
            return new ExportRequest(mode, selected == null ? Collections.emptyList() : selected);
        }
    }

    // The game's Gson 2.2.4 accepts some invalid strings even in strict mode.
    private static void validateStringEscapes(String text) {
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
            } else if (quoted && ch == '\\') {
                if (++i == text.length() || "\"\\/bfnrtu".indexOf(text.charAt(i)) == -1) {
                    throw new IllegalArgumentException();
                }
            } else if (ch < 0x20 && (quoted || "\t\r\n".indexOf(ch) == -1)) {
                throw new IllegalArgumentException();
            }
        }
    }
}
