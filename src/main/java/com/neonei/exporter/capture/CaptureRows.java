package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.neonei.exporter.io.DumpWriter;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;

/** A tick produces detached rows; only the export worker writes them to disk. */
final class CaptureRows {
    @FunctionalInterface
    private interface Write {
        void to(DumpWriter writer) throws IOException;
    }

    private final List<Write> pending = new ArrayList<>();
    private final String locale;

    CaptureRows(String locale) {
        this.locale = locale;
    }

    void row(DumpWriter.Section section, JsonObject row) {
        pending.add(writer -> writer.write(section, row));
    }

    void locale(String kind, String key, String name, JsonArray tooltip) {
        JsonObject row = object("kind", kind, "key", key, "name", name, "tooltip", tooltip);
        pending.add(writer -> writer.writeLocale(locale, row));
    }

    void domain(String domain, JsonObject row) {
        pending.add(writer -> writer.writeDomain(domain, row));
    }

    void blockTexture(String key, byte[] png) {
        pending.add(writer -> writer.writeBlockTexture(key, png));
    }

    void animation(String baseKey, List<String> frames, int[] frameTimesMs) {
        pending.add(writer -> writer.writeAnimation(baseKey, frames, frameTimesMs));
    }

    void warn(String stage, String handler, int index, String code, String message) {
        JsonObject row = object("stage", stage, "severity", "warn", "handler", handler,
                "index", index, "code", code, "message", message);
        pending.add(writer -> writer.writeDiagnostic(row));
    }

    <T> T attempt(String stage, String handler, int index, String code, Callable<T> action, T fallback)
            throws Exception {
        return isolate(action, failure -> warn(stage, handler, index, code, describe(failure)), fallback);
    }

    void flush(DumpWriter writer) throws IOException {
        for (Write write : pending) write.to(writer);
        pending.clear();
    }

    @FunctionalInterface
    interface FailureSink {
        void accept(Throwable failure) throws Exception;
    }

    @SuppressWarnings("removal") // Keep ThreadDeath fatal on Java 8 as well.
    static <T> T isolate(Callable<T> action, FailureSink sink, T fallback) throws Exception {
        try {
            return action.call();
        } catch (Throwable caught) {
            Throwable failure = caught;
            while (failure instanceof InvocationTargetException wrapper && wrapper.getCause() != null) {
                failure = wrapper.getCause();
            }
            if (failure instanceof CancellationException cancelled) throw cancelled;
            if (failure instanceof InterruptedException interrupted) throw interrupted;
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            if (failure instanceof ThreadDeath fatal) throw fatal;
            sink.accept(failure);
            return fallback;
        }
    }

    static String describe(Throwable failure) {
        String text = failure.getClass().getSimpleName();
        if (failure.getMessage() != null) text += ": " + failure.getMessage();
        return text.substring(0, Math.min(2048, text.length()));
    }

    static JsonObject object(Object... fields) {
        JsonObject row = new JsonObject();
        for (int i = 0; i < fields.length; i += 2) {
            Object value = fields[i + 1];
            row.add((String) fields[i], switch (value) {
                case null -> JsonNull.INSTANCE;
                case JsonElement element -> element;
                case Number number -> new JsonPrimitive(number);
                case Boolean flag -> new JsonPrimitive(flag);
                case String string -> new JsonPrimitive(string);
                default -> throw new IllegalArgumentException("Unsupported JSON value: " + value.getClass());
            });
        }
        return row;
    }
}
