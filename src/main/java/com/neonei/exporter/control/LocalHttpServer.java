package com.neonei.exporter.control;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.neonei.exporter.job.ExportJob;
import com.neonei.exporter.job.ExportJobManager;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

public final class LocalHttpServer implements AutoCloseable {
    private static final int MAX_BODY = 64 * 1024;
    private static final Pattern LOOPBACK_HOST = Pattern.compile("(?:127\\.0\\.0\\.1|localhost)(?::([0-9]{1,5}))?",
            Pattern.CASE_INSENSITIVE);

    private final ExportJobManager jobs;
    private final StatusSupplier status;
    private final HandlerInspector handlers;
    private final Runnable quitAction;
    private final HttpServer server;
    private final ExecutorService executor;
    private final Path connectionFile;
    private final byte[] connectionInfo;
    private final byte[] authorization;
    private boolean closed;

    public LocalHttpServer(Path gameDir, ExportJobManager jobs, StatusSupplier status, HandlerInspector handlers)
            throws IOException {
        this(gameDir, jobs, status, handlers, null);
    }

    public LocalHttpServer(Path gameDir, ExportJobManager jobs, StatusSupplier status, HandlerInspector handlers,
                           Runnable quitAction) throws IOException {
        this.jobs = jobs;
        this.status = status;
        this.handlers = handlers;
        this.quitAction = quitAction;

        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        StringBuilder token = new StringBuilder(64);
        for (byte value : nonce) {
            token.append(Character.forDigit((value & 0xf0) >>> 4, 16));
            token.append(Character.forDigit(value & 0xf, 16));
        }
        authorization = ("Bearer " + token).getBytes(UTF_8);
        // HotSpot exposes the current PID as the prefix of pid@hostname on Java 8.
        String process = ManagementFactory.getRuntimeMXBean().getName();
        long pid = Long.parseLong(process.split("@", 2)[0]);

        Path dir = Files.createDirectories(gameDir.resolve("neonei-exporter"));
        connectionFile = dir.resolve("connection.json");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        executor = Executors.newFixedThreadPool(2, task -> {
            Thread thread = new Thread(task, "NeoNEI HTTP control");
            thread.setDaemon(true);
            return thread;
        });
        JsonObject connection = new JsonObject();
        connection.addProperty("protocol", 1);
        connection.addProperty("port", server.getAddress().getPort());
        connection.addProperty("token", token.toString());
        connection.addProperty("pid", pid);
        connection.addProperty("mcVersion", "1.7.10");
        connectionInfo = connection.toString().getBytes(UTF_8);
        try {
            server.setExecutor(executor);
            server.createContext("/", this::handle);
            server.start();
            Path temporary = Files.createTempFile(dir, ".connection-", ".tmp");
            try {
                Files.write(temporary, connectionInfo);
                Files.move(temporary, connectionFile, ATOMIC_MOVE, REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException | RuntimeException failure) {
            server.stop(0);
            executor.shutdownNow();
            throw failure;
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            var host = LOOPBACK_HOST.matcher(header(exchange, "Host"));
            if (!host.matches() || (host.group(1) != null && !validPort(host.group(1)))) {
                throw new HttpError(403, "invalid_host", "Host must be 127.0.0.1 or localhost");
            }
            if (!MessageDigest.isEqual(authorization, header(exchange, "Authorization").getBytes(UTF_8))) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                throw new HttpError(401, "unauthorized", "A valid bearer token is required");
            }
            dispatch(exchange);
        } catch (HttpError error) {
            sendError(exchange, error.status, error.code, error.getMessage());
        } catch (ExportJobManager.BusyException busy) {
            sendError(exchange, 409, "busy", busy.getMessage());
        } catch (RuntimeException failure) {
            sendError(exchange, 500, "internal_error", "Could not complete the request");
        } finally {
            exchange.close();
        }
    }

    private void dispatch(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        String expected = switch (path) {
            case "/status", "/handlers", "/job" -> "GET";
            case "/export", "/cancel", "/quit" -> "POST";
            default -> throw new HttpError(404, "not_found", "Unknown endpoint");
        };
        if (!expected.equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", expected);
            throw new HttpError(405, "method_not_allowed", "Expected " + expected);
        }
        byte[] body = readBody(exchange);
        switch (path) {
            case "/status" -> send(exchange, 200, status.status());
            case "/handlers" -> send(exchange, 200, handlers.handlers());
            case "/job" -> send(exchange, 200, requireJob(jobs.job(queryId(exchange))).toJson());
            case "/cancel" -> send(exchange, 200, requireJob(jobs.cancel()).toJson());
            case "/quit" -> {
                if (quitAction == null) throw new HttpError(501, "unsupported", "Quit is not enabled");
                ExportJob job = jobs.job(null);
                if (job != null && job.state() == ExportJob.State.RUNNING
                        && !"force=1".equals(exchange.getRequestURI().getQuery())) {
                    throw new HttpError(409, "busy", "An export job is already running");
                }
                quitAction.run();
                JsonObject response = new JsonObject();
                response.addProperty("status", "quitting");
                send(exchange, 202, response);
            }
            case "/export" -> {
                ExportRequest request;
                try {
                    request = ExportRequest.parse(body);
                } catch (IOException | IllegalStateException | IllegalArgumentException invalid) {
                    throw new HttpError(400, "invalid_export", "Expected an export mode and an optional array of handler names");
                }
                send(exchange, 202, jobs.start(request.mode(), request.handlers()).toJson());
            }
            default -> throw new AssertionError(path);
        }
    }

    private static String header(HttpExchange exchange, String name) {
        List<String> values = exchange.getRequestHeaders().get(name);
        return values != null && values.size() == 1 ? values.get(0) : "";
    }

    private static boolean validPort(String value) {
        int port = Integer.parseInt(value);
        return port > 0 && port <= 65535;
    }

    private static String queryId(HttpExchange exchange) {
        String query = exchange.getRequestURI().getQuery();
        if (query == null) return null;
        if (!query.startsWith("id=") || query.length() == 3 || query.indexOf('&') != -1) {
            throw new HttpError(400, "invalid_query", "Expected a single job id");
        }
        return query.substring(3);
    }

    private static byte[] readBody(HttpExchange exchange) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = exchange.getRequestBody().read(buffer)) != -1) {
            if (count > MAX_BODY - body.size()) {
                throw new HttpError(413, "body_too_large", "Request body is limited to 64 KiB");
            }
            body.write(buffer, 0, count);
        }
        return body.toByteArray();
    }

    private static ExportJob requireJob(ExportJob job) {
        if (job == null) throw new HttpError(404, "job_not_found", "No matching export job");
        return job;
    }

    private static void sendError(HttpExchange exchange, int status, String code, String message) throws IOException {
        JsonObject error = new JsonObject();
        error.addProperty("code", code);
        error.addProperty("message", message);
        JsonObject response = new JsonObject();
        response.add("error", error);
        send(exchange, status, response);
    }

    private static void send(HttpExchange exchange, int status, JsonElement json) throws IOException {
        byte[] body = json.toString().getBytes(UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        server.stop(0);
        executor.shutdownNow();
        if (Files.isRegularFile(connectionFile) && Arrays.equals(Files.readAllBytes(connectionFile), connectionInfo)) {
            Files.deleteIfExists(connectionFile);
        }
    }

    private static final class HttpError extends RuntimeException {
        private final int status;
        private final String code;

        private HttpError(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }
}
