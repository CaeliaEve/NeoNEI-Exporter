package com.neonei.exporter.capture;

import cpw.mods.fml.relauncher.ReflectionHelper;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.data.AnimationMetadataSection;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;

final class SpriteAnimationExtractor {
    static final int MAX_UNIQUE_FRAMES = 128;
    static final int MAX_SEQUENCE_LENGTH = 256;
    static final int MAX_SPRITE_FRAMES = 128;
    static final int TICK_MS = 50;

    private record Playback(int[] indices, int[] ticks) {}

    /** Pass pixels are already scaled and tinted; the arrays describe playback in atlas ticks. */
    record Layer(List<int[]> frames, int[] indices, int[] ticks) {
        static Layer still(BufferedImage image) {
            return new Layer(List.of(pixels(image)), new int[]{0}, new int[]{1});
        }
    }

    record ExtractedAnimation(List<byte[]> uniqueFramesPng, int[] sequenceToUniqueIndex, int[] frameTimesMs) {
        String frameKey(String baseKey, int index) {
            return index == 0 ? baseKey : baseKey + String.format(Locale.ROOT, "_f%02d", index);
        }

        List<String> sequenceKeys(String baseKey) {
            List<String> frames = new ArrayList<>(sequenceToUniqueIndex.length);
            for (int index : sequenceToUniqueIndex) frames.add(frameKey(baseKey, index));
            return frames;
        }
    }

    private static final class Metadata {
        private static final Field FIELD = lookup();

        private static Field lookup() {
            try {
                return ReflectionHelper.findField(TextureAtlasSprite.class, "animationMetadata", "field_110982_k");
            } catch (Throwable ignored) {
                return null;
            }
        }

        static AnimationMetadataSection read(TextureAtlasSprite sprite) {
            try {
                return FIELD == null ? null : (AnimationMetadataSection) FIELD.get(sprite);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    static ExtractedAnimation extract(TextureAtlasSprite sprite, int tint, int targetSize) {
        try {
            if (sprite == null || !sprite.hasAnimationMetadata()) return null;
            int count = sprite.getFrameCount(), width = sprite.getIconWidth(), height = sprite.getIconHeight();
            if (count <= 1 || width <= 0 || height <= 0) return null;
            Playback playback = atlasPlayback(Metadata.read(sprite), count);
            return extractFrames(index -> framePixels(sprite, index), count, width, height,
                    playback.indices(), playback.ticks(), tint, targetSize);
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static ExtractedAnimation extractFromFrames(List<int[]> rawFrames, int width, int height, int[] frameIndices,
                                                int[] frameTicks, int tint, int targetSize) throws IOException {
        if (frameIndices.length != frameTicks.length) return null;
        Playback playback = spritePlayback(rawFrames.size(), frameIndices.length, i -> frameIndices[i], i -> frameTicks[i]);
        return extractFrames(rawFrames::get, rawFrames.size(), width, height,
                playback.indices(), playback.ticks(), tint, targetSize);
    }

    static Layer atlasLayer(TextureAtlasSprite sprite, int tint, int size) {
        var meta = Metadata.read(sprite);
        int count = sprite.getFrameCount(), width = sprite.getIconWidth(), height = sprite.getIconHeight();
        if (meta == null || count <= 0 || width <= 0 || height <= 0) return null;
        if (count <= MAX_SPRITE_FRAMES && meta.getFrameCount() > MAX_SEQUENCE_LENGTH) return null;
        Playback playback = atlasPlayback(meta, count);
        int[] indices = playback.indices();
        List<int[]> frames = new ArrayList<>();
        Map<Integer, Integer> converted = new HashMap<>();
        for (int i = 0; i < indices.length; i++) {
            int raw = indices[i];
            if (raw < 0 || raw >= count) return null;
            Integer index = converted.get(raw);
            if (index == null) {
                int[] argb = framePixels(sprite, raw);
                if (argb == null || argb.length != (long) width * height) return null;
                index = frames.size();
                converted.put(raw, index);
                frames.add(pixels(image(argb, width, height, tint, size)));
            }
            indices[i] = index;
        }
        return new Layer(frames, indices, playback.ticks());
    }

    private static Playback atlasPlayback(AnimationMetadataSection meta, int count) {
        int explicit = meta == null ? 0 : meta.getFrameCount();
        if (explicit > 0) return spritePlayback(count, explicit, meta::getFrameIndex, meta::getFrameTimeSingle);
        int ticks = meta == null ? 2 : meta.getFrameTime();
        return spritePlayback(count, count, i -> i, i -> ticks);
    }

    private static Playback spritePlayback(int count, int length, IntUnaryOperator frameAt, IntUnaryOperator ticksAt) {
        return count > MAX_SPRITE_FRAMES ? stridePlayback(length, frameAt, ticksAt)
                : playback(Math.min(length, MAX_SEQUENCE_LENGTH), 1, frameAt, ticksAt);
    }

    private static Playback stridePlayback(int length, IntUnaryOperator frameAt, IntUnaryOperator ticksAt) {
        return playback(length, length == 0 ? 1 : (length - 1) / MAX_SPRITE_FRAMES + 1, frameAt, ticksAt);
    }

    private static Playback playback(int length, int stride, IntUnaryOperator frameAt, IntUnaryOperator ticksAt) {
        int samples = length == 0 ? 0 : (length - 1) / stride + 1;
        int[] indices = new int[samples], ticks = new int[samples];
        for (int sample = 0, start = 0; start < length; sample++) {
            int end = start + Math.min(stride, length - start);
            indices[sample] = frameAt.applyAsInt(start);
            // Hold the sampled frame for every step it represents, including a shorter final group.
            long duration = 0;
            for (int i = start; i < end; i++) duration += Math.max(1, ticksAt.applyAsInt(i));
            ticks[sample] = (int) Math.min(Integer.MAX_VALUE, duration);
            start = end;
        }
        return new Playback(indices, ticks);
    }

    private static int[] framePixels(TextureAtlasSprite sprite, int frame) {
        int[][] mipmaps = sprite.getFrameTextureData(frame);
        return mipmaps == null || mipmaps.length == 0 ? null : mipmaps[0];
    }

    static ExtractedAnimation composite(List<Layer> layers, int width, int height) throws IOException {
        int[] positions = new int[layers.size()], remaining = new int[layers.size()];
        int[][] timeline = new int[MAX_SEQUENCE_LENGTH][];
        int[] ticks = new int[MAX_SEQUENCE_LENGTH];
        for (int i = 0; i < remaining.length; i++) remaining[i] = Math.max(1, layers.get(i).ticks()[0]);
        for (int event = 0; event < MAX_SEQUENCE_LENGTH; event++) {
            long duration = Long.MAX_VALUE;
            for (int i = 0; i < layers.size(); i++) {
                if (layers.get(i).indices().length > 1) duration = Math.min(duration, remaining[i]);
            }
            if (duration == Long.MAX_VALUE) return null;
            timeline[event] = positions.clone();
            ticks[event] = (int) duration;

            // Every tick up to the next pass transition has the same composite.
            boolean wrapped = true;
            for (int i = 0; i < layers.size(); i++) {
                Layer layer = layers.get(i);
                if (layer.indices().length == 1) continue;
                remaining[i] -= (int) duration;
                if (remaining[i] == 0) {
                    positions[i] = (positions[i] + 1) % layer.indices().length;
                    remaining[i] = Math.max(1, layer.ticks()[positions[i]]);
                }
                wrapped &= positions[i] == 0 && remaining[i] == Math.max(1, layer.ticks()[0]);
            }
            if (wrapped) {
                Playback playback = stridePlayback(event + 1, i -> i, i -> ticks[i]);
                return composite(layers, width, height, timeline, playback);
            }
        }
        // An incomplete joint cycle would loop with incorrect timings.
        return null;
    }

    private static ExtractedAnimation composite(List<Layer> layers, int width, int height, int[][] timeline,
                                                Playback playback) throws IOException {
        FrameSequence output = new FrameSequence();
        for (int step = 0; step < playback.indices().length; step++) {
            int[] positions = timeline[playback.indices()[step]];
            int[] argb = new int[width * height];
            for (int i = 0; i < layers.size(); i++) {
                Layer layer = layers.get(i);
                int[] over = layer.frames().get(layer.indices()[positions[i]]);
                for (int p = 0; p < argb.length; p++) argb[p] = sourceOver(argb[p], over[p]);
            }
            int index = output.intern(png(image(argb, width, height, 0xFFFFFF, 0)));
            output.append(index, (long) playback.ticks()[step] * TICK_MS);
        }
        return output.animation();
    }

    private static int sourceOver(int under, int over) {
        int alpha = over >>> 24, previous = under >>> 24;
        if (alpha == 0) return under;
        if (alpha == 255 || previous == 0) return over;
        int top = alpha * 255, bottom = previous * (255 - alpha), total = top + bottom;
        int result = ((total + 127) / 255) << 24;
        for (int shift = 0; shift <= 16; shift += 8) {
            int channel = (((over >>> shift) & 255) * top + ((under >>> shift) & 255) * bottom + total / 2) / total;
            result |= channel << shift;
        }
        return result;
    }

    static ExtractedAnimation deduplicateFboFrames(List<BufferedImage> frames, int[] timesMs) throws IOException {
        if (frames.size() != timesMs.length) return null;
        FrameSequence output = new FrameSequence();
        for (int i = 0; i < Math.min(frames.size(), MAX_UNIQUE_FRAMES); i++) {
            output.append(output.intern(png(frames.get(i))), timesMs[i]);
        }
        return output.animation();
    }

    private static ExtractedAnimation extractFrames(IntFunction<int[]> rawFrames, int frameCount, int width, int height,
                                                     int[] frameIndices, int[] frameTicks, int tint, int targetSize)
            throws IOException {
        if (width <= 0 || height <= 0 || frameIndices.length != frameTicks.length) return null;
        int limit = Math.min(frameIndices.length, MAX_SEQUENCE_LENGTH);
        FrameSequence output = new FrameSequence();
        Map<Integer, Integer> indices = new HashMap<>();
        for (int i = 0; i < limit; i++) {
            int frame = frameIndices[i];
            if (frame < 0 || frame >= frameCount) continue;
            Integer index = indices.get(frame);
            if (index == null) {
                int[] pixels = rawFrames.apply(frame);
                if (pixels == null || pixels.length != (long) width * height) continue;
                index = output.intern(png(image(pixels, width, height, tint, targetSize)));
                if (index < 0) break;
                indices.put(frame, index);
            }
            output.append(index, (long) Math.max(1, frameTicks[i]) * TICK_MS);
        }
        return output.animation();
    }

    private static final class FrameSequence {
        private final List<byte[]> pngs = new ArrayList<>();
        private final Map<ByteBuffer, Integer> hashes = new HashMap<>();
        private final MessageDigest digest = sha256();
        private final int[] sequence = new int[MAX_SEQUENCE_LENGTH], times = new int[MAX_SEQUENCE_LENGTH];
        private int length;

        int intern(byte[] png) {
            ByteBuffer hash = ByteBuffer.wrap(digest.digest(png));
            Integer index = hashes.get(hash);
            if (index != null) return index;
            if (pngs.size() >= MAX_UNIQUE_FRAMES) return -1;
            index = pngs.size();
            hashes.put(hash, index);
            pngs.add(png);
            return index;
        }

        void append(int index, long duration) {
            if (length > 0 && sequence[length - 1] == index) {
                times[length - 1] = (int) Math.min(Integer.MAX_VALUE, times[length - 1] + duration);
            } else {
                sequence[length] = index;
                times[length++] = (int) Math.min(Integer.MAX_VALUE, duration);
            }
        }

        ExtractedAnimation animation() {
            if (pngs.size() <= 1) return null;
            return new ExtractedAnimation(List.copyOf(pngs), Arrays.copyOf(sequence, length), Arrays.copyOf(times, length));
        }
    }

    static byte[] tintedPng(BufferedImage source, int tint, int size) throws IOException {
        return png(image(pixels(source), source.getWidth(), source.getHeight(), tint, size));
    }

    private static int[] pixels(BufferedImage source) {
        return source.getRGB(0, 0, source.getWidth(), source.getHeight(), null, 0, source.getWidth());
    }

    static BufferedImage image(int[] source, int width, int height, int tint, int targetSize) {
        int w = targetSize > 0 ? targetSize : width, h = targetSize > 0 ? targetSize : height;
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        if (w == width && h == height && (tint & 0xFFFFFF) == 0xFFFFFF) {
            image.setRGB(0, 0, w, h, source, 0, width);
            return image;
        }
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int pixel = source[(y * height / h) * width + x * width / w];
            int red = ((pixel >>> 16) & 255) * ((tint >>> 16) & 255) / 255;
            int green = ((pixel >>> 8) & 255) * ((tint >>> 8) & 255) / 255;
            int blue = (pixel & 255) * (tint & 255) / 255;
            pixels[y * w + x] = (pixel & 0xFF000000) | red << 16 | green << 8 | blue;
        }
        image.setRGB(0, 0, w, h, pixels, 0, w);
        return image;
    }

    static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", bytes)) throw new IOException("No PNG encoder is available");
        return bytes.toByteArray();
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
