package com.neonei.exporter.capture;

/** Reuses the same identity and locale projection as data exports, with no recipe loading. */
final class LocaleCollector {
    void collect(CaptureSession session, RecipeCollector recipes) throws Exception {
        var catalog = new ItemFluidCollector().collect(session);
        var hidden = new HiddenItemCollector(catalog.indexedKeys());
        recipes.collectHiddenCatalysts(session, hidden);
        hidden.flush(session, catalog, false, true, false);
        recipes.collect(session, true);
    }
}
