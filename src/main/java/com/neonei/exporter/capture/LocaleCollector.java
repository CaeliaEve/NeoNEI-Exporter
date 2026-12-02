package com.neonei.exporter.capture;

/** Reuses the same identity and locale projection as data exports, with no recipe loading. */
final class LocaleCollector {
    void collect(CaptureSession session, RecipeCollector recipes) throws Exception {
        new ItemFluidCollector().collect(session);
        recipes.collect(session, true);
    }
}
