package com.neonei.exporter;

import com.neonei.exporter.runtime.ClientTaskQueue;
import cpw.mods.fml.common.gameevent.TickEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static cpw.mods.fml.common.gameevent.TickEvent.Phase.END;
import static cpw.mods.fml.common.gameevent.TickEvent.Phase.START;
import static org.junit.jupiter.api.Assertions.*;

class ClientTaskQueueTest {
    @Test
    void gameBudgetDefersTheNextTaskAndRenderStepsRunOnTheirOwnTick() {
        ClientTaskQueue tasks = new ClientTaskQueue();
        var game = tasks.call(() -> {
            Thread.sleep(8);
            throw new IllegalStateException("task failed");
        });
        var next = tasks.call(() -> "next");
        List<CompletableFuture<Integer>> renders = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            int step = i;
            renders.add(tasks.callOnRender(() -> step));
        }

        tasks.onClientTick(new TickEvent.ClientTickEvent(START));
        tasks.onRenderTick(new TickEvent.RenderTickEvent(START, 0));
        assertFalse(game.isDone());
        assertFalse(renders.get(0).isDone());

        tasks.onClientTick(new TickEvent.ClientTickEvent(END));
        assertEquals("task failed", assertThrows(CompletionException.class, game::join).getCause().getMessage());
        assertFalse(next.isDone());
        assertFalse(renders.get(0).isDone());

        tasks.onRenderTick(new TickEvent.RenderTickEvent(END, 0));
        for (int i = 0; i < 4; i++) assertEquals(i, renders.get(i).join());
        assertFalse(renders.get(4).isDone());
        assertFalse(next.isDone());
        tasks.onRenderTick(new TickEvent.RenderTickEvent(END, 0));
        assertEquals(4, renders.get(4).join());
        tasks.onClientTick(new TickEvent.ClientTickEvent(END));
        assertEquals("next", next.join());
    }
}
