package com.neonei.exporter.capture;

import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportContext;
import net.minecraft.item.ItemStack;

import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

final class CaptureSession {
    @FunctionalInterface
    interface Step<T> {
        T run(CaptureRows rows) throws Exception;
    }

    @FunctionalInterface
    interface IndexedStep {
        void run(int index, CaptureRows rows) throws Exception;
    }

    private static final long TICK_BUDGET = TimeUnit.MILLISECONDS.toNanos(5);

    final ExportContext ctx;
    final DumpWriter writer;
    private final GameEnvironment.State state;
    private BiConsumer<StackSerializer.ItemRef, ItemStack> itemObserver;

    CaptureSession(ExportContext ctx, DumpWriter writer, GameEnvironment.State state) {
        this.ctx = ctx;
        this.writer = writer;
        this.state = state;
    }

    <T> T game(Step<T> step) throws Exception {
        CaptureRows rows = newRows();
        var observer = itemObserver;
        T result = ctx.onGameThread(() -> {
            verify();
            T value;
            if (observer == null) value = step.run(rows);
            else try (var ignored = StackSerializer.observe(observer)) {
                value = step.run(rows);
            }
            verify();
            return value;
        });
        rows.flush(writer);
        return result;
    }

    void setItemObserver(BiConsumer<StackSerializer.ItemRef, ItemStack> observer) {
        itemObserver = observer;
    }

    <T> T render(Callable<T> step) throws Exception {
        return ctx.onRenderThread(() -> {
            verify();
            T result = step.call();
            verify();
            return result;
        });
    }

    void batches(String stage, int size, int limit, IndexedStep step) throws Exception {
        progress(stage, 0, size);
        for (int start = 0; start < size;) {
            final int from = start;
            start = game(rows -> {
                long deadline = System.nanoTime() + TICK_BUDGET;
                int index = from;
                do {
                    ctx.checkCancelled();
                    step.run(index++, rows);
                } while (index < size && index - from < limit && System.nanoTime() < deadline);
                return index;
            });
            progress(stage, start, size);
        }
    }

    CaptureRows newRows() {
        return new CaptureRows(state.locale());
    }

    void progress(String stage, int done, int total) {
        ctx.reportProgress(stage, done, total, writer.diagnosticsCount());
    }

    private void verify() {
        ctx.checkCancelled();
        GameEnvironment.requireWorld(state.world());
    }
}
