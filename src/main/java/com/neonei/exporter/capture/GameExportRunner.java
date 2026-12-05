package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportContext;
import com.neonei.exporter.job.ExportJobManager;
import com.neonei.exporter.job.ExportMode;
import com.neonei.exporter.job.ExportRunner;
import com.neonei.exporter.runtime.ClientTaskQueue;
import cpw.mods.fml.common.Loader;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class GameExportRunner implements ExportRunner {
    private final RecipeCollector recipes = new RecipeCollector();

    private record Start(GameEnvironment.State state, JsonObject environment) {}

    @Override
    public void run(ExportContext ctx) throws Exception {
        Start start = ctx.onGameThread(() -> {
            var state = GameEnvironment.inspect();
            if (!state.inWorld()) throw new IllegalStateException("Join a world before exporting");
            if (!state.neiLoaded()) throw new IllegalStateException("Wait until NEI finishes loading its item list");
            return new Start(state, GameEnvironment.manifest(state));
        });
        try (DumpWriter writer = new DumpWriter(ctx.outputDir(), ctx.mode(), start.state().locale(), start.environment())) {
            CaptureSession session = new CaptureSession(ctx, writer, start.state());
            switch (ctx.mode()) {
                case LOCALE -> {
                    new LocaleCollector().collect(session, recipes);
                    collectDomains(session, null, true);
                }
                case DATA, ALL -> {
                    var catalog = new ItemFluidCollector().collect(session);
                    var hidden = new HiddenItemCollector(catalog.indexedKeys());
                    recipes.collectHiddenCatalysts(session, hidden);
                    session.setItemObserver(hidden::recordReferenced);
                    try {
                        recipes.collect(session, false);
                        collectDomains(session, catalog, false);
                    } finally {
                        session.setItemObserver(null);
                    }
                    hidden.flush(session, catalog, true, true, ctx.mode() == ExportMode.ALL);
                    if (ctx.mode() == ExportMode.ALL) {
                        recipes.collectIconTargets(session, catalog);
                        new IconCollector().collect(session, catalog);
                    }
                }
                case ICONS -> {
                    var catalog = new ItemFluidCollector().collect(session);
                    recipes.collectIconTargets(session, catalog);
                    new IconCollector().collect(session, catalog);
                }
            }
            session.progress("finish", 0, 1);
            session.game(rows -> null);
            session.progress("finish", 1, 1);
            writer.finish();
        }
    }

    private static void collectDomains(CaptureSession session, ItemFluidCollector.CapturedCatalog catalog,
                                       boolean localeOnly) throws Exception {
        if (Loader.isModLoaded("gregtech")) {
            new GtDomainCollector().collect(session, localeOnly);
            new GtOreVeinCollector().collect(session, localeOnly);
            new GtSmallOreCollector().collect(session, localeOnly);
            new GtUndergroundFluidCollector().collect(session, localeOnly);
        }
        if (Loader.isModLoaded("structurelib")) new StructureDomainCollector().collect(session, localeOnly);
        if (Loader.isModLoaded("Thaumcraft")) new ThaumcraftDomainCollector().collect(session, catalog, localeOnly);
        if (Loader.isModLoaded("Forestry")) new GeneticsDomainCollector().collect(session, catalog, localeOnly);
        if (Loader.isModLoaded("cropsnh")) new CropsNhDomainCollector().collect(session, localeOnly);
        if (Loader.isModLoaded("mobsinfo")) new MobsInfoDomainCollector().collect(session, localeOnly);
        if (Loader.isModLoaded("TConstruct")) new TConstructMaterialCollector().collect(session, localeOnly);
    }

    public JsonObject status(ClientTaskQueue tasks, ExportJobManager jobs) {
        return readClient(tasks, () -> GameEnvironment.inspect().status(RecipeCollector.handlerCount(), jobs.job(null)));
    }

    public JsonArray handlers(ClientTaskQueue tasks) {
        return readClient(tasks, recipes::inspect);
    }

    private static <T> T readClient(ClientTaskQueue tasks, Callable<T> step) {
        CompletableFuture<T> result = tasks.call(step);
        try {
            return result.get(3, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Client inspection was interrupted", interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IllegalStateException("Client inspection failed", failure);
        } finally {
            result.cancel(false);
        }
    }
}
