package com.neonei.exporter.job;

import com.neonei.exporter.runtime.ClientTaskQueue;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ExportContext {
    interface Progress {
        void update(String stage, long completed, long total, long diagnosticsCount);
    }

    private final String id;
    private final ExportMode mode;
    private final List<String> handlers;
    private final Path outputDir;
    private final ClientTaskQueue clientTasks;
    private final AtomicBoolean cancelled;
    private final Progress progress;

    ExportContext(String id, ExportMode mode, List<String> handlers, Path outputDir,
                  ClientTaskQueue clientTasks, AtomicBoolean cancelled, Progress progress) {
        this.id = id;
        this.mode = mode;
        this.handlers = handlers;
        this.outputDir = outputDir;
        this.clientTasks = clientTasks;
        this.cancelled = cancelled;
        this.progress = progress;
    }

    public String id() { return id; }
    public ExportMode mode() { return mode; }
    public List<String> handlers() { return handlers; }
    public Path outputDir() { return outputDir; }
    public boolean isCancelled() { return cancelled.get(); }

    public void checkCancelled() {
        if (isCancelled()) throw new CancellationException("Export cancelled");
    }

    public void reportProgress(String stage, long completed, long total, long diagnosticsCount) {
        checkCancelled();
        Objects.requireNonNull(stage, "stage");
        if (completed < 0 || total < completed || diagnosticsCount < 0) {
            throw new IllegalArgumentException("Invalid export progress");
        }
        progress.update(stage, completed, total, diagnosticsCount);
    }

    /** Run a short step on the client tick and wait for it on the export worker. */
    public <T> T onGameThread(Callable<T> task) throws Exception {
        checkCancelled();
        return await(clientTasks.call(task));
    }

    /** Run a short step on the render tick and wait for it on the export worker. */
    public <T> T onRenderThread(Callable<T> task) throws Exception {
        checkCancelled();
        return await(clientTasks.callOnRender(task));
    }

    /** Queue GL cleanup even when cancellation interrupts a render step. */
    public void enqueueRenderCleanup(Runnable cleanup) {
        clientTasks.enqueueRender(cleanup);
    }

    private <T> T await(CompletableFuture<T> result) throws Exception {
        try {
            while (true) {
                checkCancelled();
                try {
                    T value = result.get(50, TimeUnit.MILLISECONDS);
                    checkCancelled();
                    return value;
                } catch (TimeoutException waitingForTick) {
                    // Poll cancellation even when there are no client or render ticks.
                } catch (ExecutionException failure) {
                    if (failure.getCause() instanceof Exception exception) throw exception;
                    if (failure.getCause() instanceof Error error) throw error;
                    throw failure;
                }
            }
        } finally {
            result.cancel(false);
        }
    }
}
