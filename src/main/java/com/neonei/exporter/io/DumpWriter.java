package com.neonei.exporter.io;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.neonei.exporter.job.ExportMode;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** One export worker writes rows in order. Closing without finish rolls back the staging directory. */
public final class DumpWriter implements Closeable {
    private static final Pattern COMPONENT = Pattern.compile("[a-zA-Z0-9_-]+");
    private static final Pattern ICON_KEY = Pattern.compile("[if]_[a-f0-9]{16}(_f([0-9]{2}|[1-9][0-9]{2}))?");
    private static final Pattern BLOCK_TEXTURE_KEY = Pattern.compile("b_[a-f0-9]{16}(_f([0-9]{2}|[1-9][0-9]{2}))?");
    private static final Pattern ANIMATION_KEY = Pattern.compile("[ifb]_[a-f0-9]{16}");

    public enum Section {
        ITEMS("items", "items"), FLUIDS("fluids", "fluids"), ORE_DICT("ore_dict", "oreGroups"),
        GROUPS("groups", "groups"), CATEGORIES("categories", "categories"), RECIPES("recipes", "recipes");

        private final String file;
        private final String count;

        Section(String file, String count) {
            this.file = file;
            this.count = count;
        }
    }

    private final Path outputDir;
    private final Path staging;
    private final ExportMode mode;
    private final String locale;
    private final JsonObject environment;
    private final Instant createdAt = Instant.now();
    private final Map<String, Long> counts = new LinkedHashMap<>();
    private final Map<String, BufferedWriter> streams = new LinkedHashMap<>();
    private final Map<String, JsonObject> animations = new LinkedHashMap<>();
    private final List<Closeable> resources = new ArrayList<>();
    private final Set<String> iconKeys = new HashSet<>();
    private final Set<String> blockTextureKeys = new HashSet<>();
    private BufferedWriter diagnostics;
    private TarWriter icons;
    private TarWriter blockTextures;
    private boolean closed;
    private boolean failed;

    public DumpWriter(Path outputDir, ExportMode mode, String locale, JsonObject environment) throws IOException {
        this.outputDir = outputDir.toAbsolutePath().normalize();
        if (this.outputDir.getFileName() == null) throw new IllegalArgumentException("Dump directory must have a name");
        this.staging = this.outputDir.resolveSibling(this.outputDir.getFileName() + ".tmp");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.locale = component(locale);
        this.environment = Objects.requireNonNull(environment, "environment");
        for (Section section : Section.values()) counts.put(section.count, 0L);
        for (String count : new String[]{"domains", "locales", "icons", "diagnostics"}) counts.put(count, 0L);

        Files.createDirectories(this.outputDir.getParent());
        ensureTargetAbsent();
        Files.createDirectory(staging);
        try {
            if (mode != ExportMode.LOCALE) openDiagnostics();
            if (hasData()) {
                for (Section section : Section.values()) stream(section.file);
                stream("domains/gt_materials");
                stream("domains/gt_circuits");
            }
            if (mode != ExportMode.ICONS) stream("locales/" + locale);
            if (mode == ExportMode.ICONS || mode == ExportMode.ALL) {
                icons = track(new TarWriter(new BufferedOutputStream(
                        Files.newOutputStream(staging.resolve("icons.tar"), CREATE_NEW, WRITE))));
            }
        } catch (IOException | RuntimeException failure) {
            abort(failure);
            throw failure;
        }
    }

    public void write(Section section, JsonObject row) throws IOException {
        requireOpen();
        if (!hasData()) throw new IllegalStateException("This mode does not write data files");
        writeRow(section.file, section.count, row);
    }

    public void writeDomain(String name, JsonObject row) throws IOException {
        requireOpen();
        if (!hasData()) throw new IllegalStateException("This mode does not write domains");
        writeRow("domains/" + component(name), "domains", row);
    }

    public void writeLocale(String locale, JsonObject row) throws IOException {
        requireOpen();
        if (mode == ExportMode.ICONS) throw new IllegalStateException("This mode does not write locales");
        writeRow("locales/" + component(locale), "locales", row);
    }

    public void writeIcon(String iconKey, byte[] png) throws IOException {
        requireOpen();
        if (icons == null) throw new IllegalStateException("This mode does not write icons");
        if (iconKey == null || !ICON_KEY.matcher(iconKey).matches())
            throw new IllegalArgumentException("Invalid icon key");
        if (iconKeys.contains(iconKey)) return;
        Objects.requireNonNull(png, "png");
        try {
            icons.addEntry(iconKey + ".png", png);
            iconKeys.add(iconKey);
            increment("icons");
        } catch (IOException failure) {
            failed = true;
            throw failure;
        }
    }

    public void writeBlockTexture(String key, byte[] png) throws IOException {
        requireOpen();
        if (!hasData()) throw new IllegalStateException("This mode does not write block textures");
        if (key == null || !BLOCK_TEXTURE_KEY.matcher(key).matches())
            throw new IllegalArgumentException("Invalid block texture key");
        if (blockTextureKeys.contains(key)) return;
        Objects.requireNonNull(png, "png");
        try {
            if (blockTextures == null) {
                blockTextures = track(new TarWriter(new BufferedOutputStream(
                        Files.newOutputStream(staging.resolve("block_textures.tar"), CREATE_NEW, WRITE))));
            }
            blockTextures.addEntry(key + ".png", png);
            blockTextureKeys.add(key);
        } catch (IOException failure) {
            failed = true;
            throw failure;
        }
    }

    public void writeAnimation(String baseKey, List<String> frames, int[] frameTimesMs) throws IOException {
        requireOpen();
        if (baseKey == null || !ANIMATION_KEY.matcher(baseKey).matches())
            throw new IllegalArgumentException("Invalid animation base key");
        if (frames == null || frameTimesMs == null || frames.size() < 2 || frames.size() != frameTimesMs.length)
            throw new IllegalArgumentException("Invalid animation sequence length");
        JsonArray keys = new JsonArray();
        JsonArray times = new JsonArray();
        int index = 0;
        for (String frame : frames) {
            if (frame == null || !(ICON_KEY.matcher(frame).matches() || BLOCK_TEXTURE_KEY.matcher(frame).matches()))
                throw new IllegalArgumentException("Invalid animation frame key");
            int duration = frameTimesMs[index++];
            if (duration <= 0) throw new IllegalArgumentException("Invalid animation frame time");
            keys.add(new JsonPrimitive(frame));
            times.add(new JsonPrimitive(duration));
        }
        JsonObject animation = new JsonObject();
        animation.add("frames", keys);
        animation.add("frameTimesMs", times);
        animations.putIfAbsent(baseKey, animation);
    }

    public void writeDiagnostic(JsonObject row) throws IOException {
        requireOpen();
        if (diagnostics == null) openDiagnostics();
        writeRow(null, "diagnostics", row);
    }

    private void openDiagnostics() throws IOException {
        diagnostics = track(Files.newBufferedWriter(staging.resolve("diagnostics.jsonl"), UTF_8, CREATE_NEW, WRITE));
    }

    public long diagnosticsCount() {
        return counts.get("diagnostics");
    }

    /** Publish the directory only after all streams and the manifest have been written. */
    public Path finish() throws IOException {
        if (closed) throw new IllegalStateException("Dump writer is closed");
        try {
            requireOpen();
            closeResources();
            if (!animations.isEmpty()) {
                JsonObject catalog = new JsonObject();
                animations.forEach(catalog::add);
                writeJson("animations.json", catalog);
            }
            writeJson("manifest.json", manifest());
            ensureTargetAbsent();
            Files.move(staging, outputDir, ATOMIC_MOVE);
            closed = true;
            return outputDir;
        } catch (IOException | RuntimeException failure) {
            abort(failure);
            throw failure;
        }
    }

    private void writeJson(String name, JsonObject json) throws IOException {
        Path part = staging.resolve(name + ".part");
        Files.write(part, JsonText.escapeUnpairedSurrogates(json.toString()).getBytes(UTF_8), CREATE_NEW, WRITE);
        Files.move(part, staging.resolve(name), ATOMIC_MOVE);
    }

    private boolean hasData() {
        return mode == ExportMode.DATA || mode == ExportMode.ALL;
    }

    private static String component(String value) {
        if (!COMPONENT.matcher(value).matches()) throw new IllegalArgumentException("Invalid dump file name: " + value);
        return value;
    }

    private void requireOpen() throws IOException {
        if (closed) throw new IllegalStateException("Dump writer is closed");
        if (failed) throw new IOException("A previous dump write failed");
    }

    private void ensureTargetAbsent() throws IOException {
        if (Files.exists(outputDir, NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(outputDir.toString());
    }

    private void writeRow(String file, String count, JsonObject row) throws IOException {
        String text = JsonText.escapeUnpairedSurrogates(row.toString());
        try {
            BufferedWriter writer = file == null ? diagnostics : stream(file);
            writer.write(text);
            writer.write('\n');
            increment(count);
        } catch (IOException failure) {
            failed = true;
            throw failure;
        }
    }

    private void increment(String count) {
        counts.put(count, counts.get(count) + 1);
    }

    private BufferedWriter stream(String file) throws IOException {
        BufferedWriter writer = streams.get(file);
        if (writer != null) return writer;
        Path path = staging.resolve(file + ".jsonl.gz");
        Files.createDirectories(path.getParent());
        OutputStream raw = Files.newOutputStream(path, CREATE_NEW, WRITE);
        try {
            writer = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(raw), UTF_8));
        } catch (IOException failure) {
            try {
                raw.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
        streams.put(file, track(writer));
        return writer;
    }

    private <T extends Closeable> T track(T resource) {
        resources.add(resource);
        return resource;
    }

    private JsonObject manifest() {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("format", "neonei.dump");
        manifest.addProperty("version", 1);
        manifest.addProperty("dumpId", outputDir.getFileName().toString());
        manifest.addProperty("mode", mode.jsonName());
        manifest.addProperty("locale", locale);
        manifest.addProperty("createdAt", createdAt.toString());
        manifest.addProperty("exporterVersion", "0.1.0");
        manifest.add("environment", environment);
        JsonObject totals = new JsonObject();
        counts.forEach(totals::addProperty);
        manifest.add("counts", totals);
        return manifest;
    }

    private void closeResources() throws IOException {
        IOException failure = null;
        for (Closeable resource : resources) {
            try {
                resource.close();
            } catch (IOException closeFailure) {
                if (failure == null) failure = closeFailure;
                else failure.addSuppressed(closeFailure);
            }
        }
        resources.clear();
        if (failure != null) throw failure;
    }

    private void abort(Throwable failure) {
        try {
            close();
        } catch (IOException cleanup) {
            failure.addSuppressed(cleanup);
        }
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        try (Closeable cleanup = this::deleteStaging) {
            closeResources();
        }
        closed = true;
    }

    private void deleteStaging() throws IOException {
        if (!Files.exists(staging, NOFOLLOW_LINKS)) return;
        Files.walkFileTree(staging, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
