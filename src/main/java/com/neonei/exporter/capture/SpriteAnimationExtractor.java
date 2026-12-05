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

final class SpriteAnimationExtractor {
    static final int MAX_UNIQUE_FRAMES = 64;
    static final int MAX_SEQUENCE_LENGTH = 128;
    static final int TICK_MS = 50;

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
            var meta = Metadata.read(sprite);
            int explicit = meta == null ? 0 : meta.getFrameCount();
            int length = explicit > 0 ? Math.min(explicit, MAX_SEQUENCE_LENGTH) : Math.min(count, MAX_UNIQUE_FRAMES);
            int[] indices = new int[length], ticks = new int[length];
            for (int i = 0; i < length; i++) {
                indices[i] = explicit > 0 ? meta.getFrameIndex(i) : i;
                ticks[i] = explicit > 0 ? meta.getFrameTimeSingle(i) : meta == null ? 2 : meta.getFrameTime();
            }
            return extractFrames(index -> {
                int[][] mipmaps = sprite.getFrameTextureData(index);
                return mipmaps == null || mipmaps.length == 0 ? null : mipmaps[0];
            }, count, width, height, indices, ticks, tint, targetSize);
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static ExtractedAnimation extractFromFrames(List<int[]> rawFrames, int width, int height, int[] frameIndices,
                                                int[] frameTicks, int tint, int targetSize) throws IOException {
        return extractFrames(rawFrames::get, rawFrames.size(), width, height, frameIndices, frameTicks, tint, targetSize);
    }

    private static ExtractedAnimation extractFrames(IntFunction<int[]> rawFrames, int frameCount, int width, int height,
                                                     int[] frameIndices, int[] frameTicks, int tint, int targetSize)
            throws IOException {
        if (width <= 0 || height <= 0 || frameIndices.length != frameTicks.length) return null;
        int limit = Math.min(frameIndices.length, MAX_SEQUENCE_LENGTH);
        int[] sequence = new int[limit], times = new int[limit];
        int length = 0;
        List<byte[]> pngs = new ArrayList<>();
        Map<Integer, Integer> indices = new HashMap<>();
        Map<ByteBuffer, Integer> hashes = new HashMap<>();
        MessageDigest digest = sha256();
        for (int i = 0; i < limit; i++) {
            int frame = frameIndices[i];
            if (frame < 0 || frame >= frameCount) continue;
            Integer index = indices.get(frame);
            if (index == null) {
                int[] pixels = rawFrames.apply(frame);
                if (pixels == null || pixels.length != (long) width * height) continue;
                byte[] png = png(image(pixels, width, height, tint, targetSize));
                ByteBuffer hash = ByteBuffer.wrap(digest.digest(png));
                index = hashes.get(hash);
                if (index == null) {
                    if (pngs.size() >= MAX_UNIQUE_FRAMES) break;
                    index = pngs.size();
                    hashes.put(hash, index);
                    pngs.add(png);
                }
                indices.put(frame, index);
            }
            long duration = (long) Math.max(1, frameTicks[i]) * TICK_MS;
            if (length > 0 && sequence[length - 1] == index) {
                times[length - 1] = (int) Math.min(Integer.MAX_VALUE, times[length - 1] + duration);
            } else {
                sequence[length] = index;
                times[length++] = (int) Math.min(Integer.MAX_VALUE, duration);
            }
        }
        if (pngs.size() <= 1 || length <= 1) return null;
        return new ExtractedAnimation(List.copyOf(pngs), Arrays.copyOf(sequence, length), Arrays.copyOf(times, length));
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
