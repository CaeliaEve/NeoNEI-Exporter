package com.neonei.exporter.job;

import com.neonei.exporter.runtime.ClientTaskQueue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.neonei.exporter.job.ExportJob.State.*;

public final class ExportJobManager implements AutoCloseable {
    private static final int HISTORY_LIMIT = 32;

    private final ClientTaskQueue clientTasks;
    private final Path dumpsDir;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "NeoNEI export worker");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, ExportJob> history = new LinkedHashMap<>();
    private ExportRunner runner;
    private ActiveJob active;
    private ExportJob latest;
    private boolean closed;

    public ExportJobManager(ClientTaskQueue clientTasks, Path dumpsDir) {
        this.clientTasks = Objects.requireNonNull(clientTasks, "clientTasks");
        this.dumpsDir = Objects.requireNonNull(dumpsDir, "dumpsDir").toAbsolutePath().normalize();
    }

    public synchronized void registerRunner(ExportRunner runner) {
        if (closed) throw new IllegalStateException("Export job manager is closed");
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    public synchronized boolean hasRunner() {
        return runner != null;
    }

    public synchronized ExportJob start(ExportMode mode, List<String> handlers) {
        if (closed) throw new IllegalStateException("Export job manager is closed");
        if (active != null) throw new BusyException();
        ActiveJob job = new ActiveJob(Objects.requireNonNull(mode, "mode"));
        List<String> selection = Collections.unmodifiableList(new ArrayList<>(handlers));
        ExportRunner selected = runner;
        active = job;
        ExportJob started = job.snapshot(RUNNING, null, null, null);
        worker.execute(() -> run(job, selection, selected));
        return started;
    }

    /** Returns the latest job when id is null, or null when no matching job exists. */
    public synchronized ExportJob job(String id) {
        if (active != null && (id == null || active.id.equals(id))) {
            return active.snapshot(RUNNING, null, null, null);
        }
        return id == null ? latest : history.get(id);
    }

    /** Requests cancellation; the job remains running until the worker exits. */
    public synchronized ExportJob cancel() {
        if (active == null) return null;
        active.cancelled.set(true);
        return active.snapshot(RUNNING, null, null, null);
    }

    private void run(ActiveJob job, List<String> handlers, ExportRunner selected) {
        Path output = dumpsDir.resolve(job.id);
        ExportContext context = new ExportContext(job.id, job.mode, handlers, output, clientTasks, job.cancelled,
                (stage, completed, total, diagnostics) -> update(job, stage, completed, total, diagnostics));
        ExportJob.State state = SUCCEEDED;
        String error = null;
        String outputDir = null;
        try {
            context.checkCancelled();
            if (selected == null) {
                context.reportProgress("no_runner", 0, 0, 0);
            } else {
                selected.run(context);
                if (Files.isRegularFile(output.resolve("manifest.json"))) outputDir = output.toString();
            }
        } catch (CancellationException cancelled) {
            state = CANCELLED;
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            state = FAILED;
            error = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
        } finally {
            finish(job, state, outputDir, error);
        }
    }

    private synchronized void update(ActiveJob job, String stage, long completed, long total, long diagnostics) {
        job.stage = stage;
        job.completed = completed;
        job.total = total;
        job.diagnostics = diagnostics;
    }

    private synchronized void finish(ActiveJob job, ExportJob.State state, String outputDir, String error) {
        // A late cancellation cannot undo a dump that was already published.
        if (job.cancelled.get() && outputDir == null) state = CANCELLED;
        latest = job.snapshot(state, Instant.now(), outputDir, state == FAILED ? error : null);
        history.put(job.id, latest);
        if (history.size() > HISTORY_LIMIT) history.remove(history.keySet().iterator().next());
        active = null;
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (active != null) active.cancelled.set(true);
        worker.shutdown();
    }

    public static final class BusyException extends IllegalStateException {
        private BusyException() {
            super("An export job is already running");
        }
    }

    private static final class ActiveJob {
        private final String id = UUID.randomUUID().toString();
        private final ExportMode mode;
        private final Instant startedAt = Instant.now();
        private final long startNanos = System.nanoTime();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private String stage = "queued";
        private long completed;
        private long total;
        private long diagnostics;

        private ActiveJob(ExportMode mode) {
            this.mode = mode;
        }

        private ExportJob snapshot(ExportJob.State state, Instant finishedAt, String outputDir, String error) {
            return new ExportJob(id, mode, state, stage, completed, total, startedAt, finishedAt,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos), outputDir, diagnostics, error);
        }
    }
}
