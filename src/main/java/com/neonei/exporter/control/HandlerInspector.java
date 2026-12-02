package com.neonei.exporter.control;

import com.google.gson.JsonElement;

/** Supplies a snapshot of available export handlers. */
@FunctionalInterface
public interface HandlerInspector {
    JsonElement handlers();
}
