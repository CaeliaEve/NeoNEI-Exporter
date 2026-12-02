package com.neonei.exporter.capture;

import java.util.Collections;
import java.util.List;

import static com.neonei.exporter.io.DumpWriter.Section.RECIPES;

final class RecipeEmitContext {
    @FunctionalInterface
    interface RecipeStep<T> {
        void project(T source, RecipeRow row) throws Exception;
    }

    private final CaptureSession session;
    private final String category;
    private final String adapter;
    private int order;

    RecipeEmitContext(CaptureSession session, String category, String adapter) {
        this.session = session;
        this.category = category;
        this.adapter = adapter;
    }

    <T> List<T> snapshot(CaptureSession.Step<List<T>> step) throws Exception {
        return session.game(rows -> rows.attempt("recipes", category, -1, "handler_snapshot",
                () -> step.run(rows), Collections.emptyList()));
    }

    <T> void emit(List<T> recipes, RecipeStep<T> step) throws Exception {
        session.batches("recipes: " + category, recipes.size(), 128,
                (index, rows) -> emit(index, rows, row -> step.project(recipes.get(index), row)));
    }

    void emit(int count, RecipeStep<Integer> step) throws Exception {
        session.batches("recipes: " + category, count, 128,
                (index, rows) -> emit(index, rows, row -> step.project(index, row)));
    }

    @FunctionalInterface
    interface Enrichment {
        void project(int index, RecipeRow row, CaptureRows rows) throws Exception;
    }

    void emit(int count, Enrichment step) throws Exception {
        session.batches("recipes: " + category, count, 128,
                (index, rows) -> emit(index, rows, row -> step.project(index, row, rows)));
    }

    @FunctionalInterface
    private interface RowStep {
        void project(RecipeRow row) throws Exception;
    }

    private void emit(int index, CaptureRows rows, RowStep step) throws Exception {
        int next = order++;
        rows.attempt("recipes", category, index, "recipe_capture", () -> {
            RecipeRow row = new RecipeRow(category, next, adapter);
            step.project(row);
            rows.row(RECIPES, row.json());
            return null;
        }, null);
    }

    <T> T prepare(CaptureSession.Step<T> step) throws Exception {
        return session.game(rows -> rows.attempt("recipes", category, -1, "handler_load", () -> step.run(rows), null));
    }

    String category() {
        return category;
    }
}
