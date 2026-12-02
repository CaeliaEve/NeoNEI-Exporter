package com.neonei.exporter;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.neonei.exporter.control.LocalHttpServer;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportJobManager;
import com.neonei.exporter.runtime.ClientTaskQueue;
import cpw.mods.fml.common.gameevent.TickEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class LocalHttpServerTest {
    @TempDir Path gameDir;

    @Test
    void authenticatesAndControlsASingleExportThroughCancellation() throws Exception {
        Path connection = gameDir.resolve("neonei-exporter/connection.json");
        ClientTaskQueue tasks = new ClientTaskQueue();
        var workerEntered = new CountDownLatch(1);
        var selected = new AtomicReference<List<String>>();
        var collectionRan = new AtomicBoolean();
        var quit = new AtomicBoolean();
        try (var jobs = new ExportJobManager(tasks, gameDir.resolve("dumps"));
             var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                     .connectTimeout(Duration.ofSeconds(3)).build()) {
            jobs.registerRunner(ctx -> {
                selected.set(ctx.handlers());
                ctx.reportProgress("collect", 2, 7, 1);
                workerEntered.countDown();
                ctx.onGameThread(() -> collectionRan.getAndSet(true));
            });
            try (var server = new LocalHttpServer(gameDir, jobs, () -> {
                JsonObject status = new JsonObject();
                status.addProperty("ready", true);
                return status;
            }, () -> {
                JsonArray handlers = new JsonArray();
                handlers.add(new JsonPrimitive("fixture"));
                return handlers;
            }, () -> quit.set(true))) {
                JsonObject info = new JsonParser().parse(Files.readString(connection)).getAsJsonObject();
                int port = info.get("port").getAsInt();
                String token = info.get("token").getAsString();
                assertTrue(port > 0 && port <= 65535);
                assertTrue(token.matches("[a-f0-9]{64}"));
                assertEquals(1, info.get("protocol").getAsInt());
                assertEquals("1.7.10", info.get("mcVersion").getAsString());
                assertEquals(ProcessHandle.current().pid(), info.get("pid").getAsLong());
                try (var files = Files.list(connection.getParent())) {
                    assertEquals(List.of(connection), files.toList());
                }

                expectError(send(client, port, "/status", null, null), 401, "unauthorized");
                expectError(send(client, port, "/quit", null, ""), 401, "unauthorized");
                expectError(send(client, port, "/quit?force=1", "1".repeat(64), ""), 401, "unauthorized");
                expectError(send(client, port, "/quit", token, null), 405, "method_not_allowed");
                assertFalse(quit.get());
                expectError(send(client, port, "/status", "1".repeat(64), null), 401, "unauthorized");
                assertTrue(rawStatus(port, "127.0.0.1.evil.example", token, "GET /status").startsWith("HTTP/1.1 403"));
                assertTrue(rawStatus(port, "localhost:" + port, token, "GET /status").startsWith("HTTP/1.1 200"));
                assertTrue(rawStatus(port, "127.0.0.1.evil.example", token, "POST /quit").startsWith("HTTP/1.1 403"));
                assertFalse(quit.get());
                var status = send(client, port, "/status", token, null);
                assertEquals(200, status.statusCode());
                assertEquals("no-store", status.headers().firstValue("Cache-Control").orElseThrow());
                assertTrue(object(status).get("ready").getAsBoolean());
                var handlers = send(client, port, "/handlers", token, null);
                assertEquals(200, handlers.statusCode());
                assertEquals("fixture", new JsonParser().parse(handlers.body()).getAsJsonArray().get(0).getAsString());

                expectError(send(client, port, "/export", token, "{\"mode\":\"bad\"}"), 400, "invalid_export");
                expectError(send(client, port, "/export", token, "{mode:'data'}"), 400, "invalid_export");
                expectError(send(client, port, "/export", token, "{\"mode\":\"\\data\"}"), 400, "invalid_export");
                expectError(send(client, port, "/export", token, "{\"mode\":\"data\",\"handlers\":[42]}"),
                        400, "invalid_export");
                var largeBody = HttpRequest.BodyPublishers.ofInputStream(
                        () -> new ByteArrayInputStream(new byte[64 * 1024 + 1]));
                expectError(client.send(request(port, "/export", token).POST(largeBody).build(),
                        HttpResponse.BodyHandlers.ofString()), 413, "body_too_large");
                expectError(send(client, port, "/export", token, null), 405, "method_not_allowed");
                expectError(send(client, port, "/job?id=missing", token, null), 404, "job_not_found");

                var accepted = send(client, port, "/export", token, "{\"mode\":\"data\",\"handlers\":[\"fixture\"]}");
                assertEquals(202, accepted.statusCode());
                JsonObject started = object(accepted);
                String id = started.get("id").getAsString();
                assertEquals("data", started.get("mode").getAsString());
                assertEquals("RUNNING", started.get("state").getAsString());
                assertTrue(workerEntered.await(3, TimeUnit.SECONDS));
                assertEquals(List.of("fixture"), selected.get());
                expectError(send(client, port, "/export", token, "{\"mode\":\"all\"}"), 409, "busy");
                expectError(send(client, port, "/quit", token, ""), 409, "busy");
                expectError(send(client, port, "/quit?force=0", token, ""), 409, "busy");
                assertFalse(quit.get());
                assertEquals(202, send(client, port, "/quit?force=1", token, "").statusCode());
                assertTrue(quit.getAndSet(false));
                JsonObject running = object(send(client, port, "/job?id=" + id, token, null));
                assertEquals("collect", running.get("stage").getAsString());
                assertEquals(2, running.get("completed").getAsLong());
                assertEquals(7, running.get("total").getAsLong());
                assertEquals(1, running.get("diagnosticsCount").getAsLong());

                assertEquals(200, send(client, port, "/cancel", token, "").statusCode());
                var finished = awaitState(client, port, token, "CANCELLED");
                assertEquals(id, finished.get("id").getAsString());
                assertFalse(finished.get("finishedAt").isJsonNull());
                assertTrue(finished.get("outputDir").isJsonNull());
                tasks.onClientTick(new TickEvent.ClientTickEvent(TickEvent.Phase.END));
                assertFalse(collectionRan.get());

                jobs.registerRunner(ctx -> { throw new IllegalArgumentException("collector failed"); });
                assertEquals(202, send(client, port, "/export", token, "{\"mode\":\"icons\"}").statusCode());
                assertEquals("collector failed", awaitState(client, port, token, "FAILED").get("error").getAsString());
                assertEquals("CANCELLED", object(send(client, port, "/job?id=" + id, token, null))
                        .get("state").getAsString());

                jobs.registerRunner(ctx -> {
                    try (var dump = new DumpWriter(ctx.outputDir(), ctx.mode(), "en_US", new JsonObject())) {
                        ctx.checkCancelled();
                        dump.finish();
                    }
                });
                assertEquals(202, send(client, port, "/export", token, "{\"mode\":\"locale\"}").statusCode());
                JsonObject success = awaitState(client, port, token, "SUCCEEDED");
                Path output = Path.of(success.get("outputDir").getAsString());
                assertEquals(gameDir.resolve("dumps").resolve(success.get("id").getAsString()), output);
                assertTrue(Files.isRegularFile(output.resolve("manifest.json")));
                var quitting = send(client, port, "/quit", token, "");
                assertEquals(202, quitting.statusCode());
                assertEquals("{\"status\":\"quitting\"}", quitting.body());
                assertTrue(quit.get());
            }
            assertFalse(Files.exists(connection));
        }
    }

    @Test
    void quitIsUnsupportedWithoutCallback() throws Exception {
        try (var jobs = new ExportJobManager(new ClientTaskQueue(), gameDir.resolve("dumps"));
             var server = new LocalHttpServer(gameDir, jobs, JsonObject::new, JsonArray::new);
             var client = HttpClient.newHttpClient()) {
            JsonObject info = new JsonParser().parse(Files.readString(gameDir.resolve("neonei-exporter/connection.json")))
                    .getAsJsonObject();
            var response = send(client, info.get("port").getAsInt(), "/quit", info.get("token").getAsString(), "");
            expectError(response, 501, "unsupported");
            assertEquals("Quit is not enabled", object(response).getAsJsonObject("error").get("message").getAsString());
        }
    }

    private static JsonObject awaitState(HttpClient client, int port, String token, String state) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        JsonObject snapshot;
        do {
            snapshot = object(send(client, port, "/job", token, null));
            if (state.equals(snapshot.get("state").getAsString())) return snapshot;
            Thread.sleep(10);
        } while (System.nanoTime() < end);
        assertEquals(state, snapshot.get("state").getAsString());
        return snapshot;
    }

    private static HttpRequest.Builder request(int port, String path, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(3));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return builder;
    }

    private static HttpResponse<String> send(HttpClient client, int port, String path, String token, String body)
            throws Exception {
        var builder = request(port, path, token);
        if (body != null) builder.POST(HttpRequest.BodyPublishers.ofString(body));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
    }

    private static String rawStatus(int port, String host, String token, String route) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write((route + " HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: Bearer " +
                    token + "\r\nConnection: close\r\n\r\n").getBytes(US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), US_ASCII);
        }
    }

    private static JsonObject object(HttpResponse<String> response) {
        return new JsonParser().parse(response.body()).getAsJsonObject();
    }

    private static void expectError(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode(), response.body());
        JsonObject error = object(response).getAsJsonObject("error");
        assertEquals(code, error.get("code").getAsString());
        assertFalse(error.get("message").getAsString().isEmpty());
    }
}
