package com.neonei.exporter.runtime;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

/** Tick callbacks own execution; background workers only submit tasks. */
public final class ClientTaskQueue {
    private static final long GAME_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(6);
    private static final int RENDER_STEPS_PER_FRAME = 4;

    private final ConcurrentLinkedQueue<Runnable> gameTasks = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Runnable> renderTasks = new ConcurrentLinkedQueue<>();

    public <T> CompletableFuture<T> call(Callable<T> task) {
        return submit(gameTasks, task);
    }

    public CompletableFuture<Void> enqueue(Runnable task) {
        return call(asCallable(task));
    }

    public <T> CompletableFuture<T> callOnRender(Callable<T> task) {
        return submit(renderTasks, task);
    }

    public CompletableFuture<Void> enqueueRender(Runnable task) {
        return callOnRender(asCallable(task));
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        // The budget limits starting new tasks; a running task cannot be preempted.
        long start = System.nanoTime();
        do {
            if (!runNext(gameTasks)) return;
        } while (System.nanoTime() - start < GAME_BUDGET_NANOS);
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        for (int step = 0; step < RENDER_STEPS_PER_FRAME && runNext(renderTasks); step++) {
        }
    }

    private static boolean runNext(ConcurrentLinkedQueue<Runnable> queue) {
        Runnable task = queue.poll();
        if (task == null) return false;
        task.run();
        return true;
    }

    private static Callable<Void> asCallable(Runnable task) {
        Objects.requireNonNull(task, "task");
        return () -> {
            task.run();
            return null;
        };
    }

    private static <T> CompletableFuture<T> submit(ConcurrentLinkedQueue<Runnable> queue, Callable<T> task) {
        Objects.requireNonNull(task, "task");
        CompletableFuture<T> result = new CompletableFuture<>();
        Runnable pending = () -> {
            if (result.isCancelled()) return;
            try {
                result.complete(task.call());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        };
        queue.add(pending);
        result.whenComplete((value, failure) -> {
            if (result.isCancelled()) queue.remove(pending);
        });
        return result;
    }
}
