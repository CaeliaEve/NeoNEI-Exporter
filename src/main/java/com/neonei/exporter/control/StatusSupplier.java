package com.neonei.exporter.control;

import com.google.gson.JsonElement;

/** Supplies a status snapshot without accessing live game state from the HTTP thread. */
@FunctionalInterface
public interface StatusSupplier {
    JsonElement status();
}
