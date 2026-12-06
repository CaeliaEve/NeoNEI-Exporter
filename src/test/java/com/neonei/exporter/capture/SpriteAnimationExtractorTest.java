package com.neonei.exporter.capture;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.data.AnimationFrame;
import net.minecraft.client.resources.data.AnimationMetadataSection;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static com.neonei.exporter.capture.SpriteAnimationExtractor.*;
import static org.junit.jupiter.api.Assertions.*;

class SpriteAnimationExtractorTest {
    private static final int RED = 0xFFFF0000, BLUE = 0xFF0000FF;
    private static final List<int[]> PAIR = List.of(new int[]{RED}, new int[]{BLUE});

    @Test void pingPongKeepsFrameTimesAndReusesPngWithAdjacentDuplicatesMerged() throws IOException {
        var animation = extractFromFrames(List.of(new int[]{RED}, new int[]{BLUE}, new int[]{BLUE}), 1, 1,
                new int[]{0, 1, 2, 0, 1, 0}, new int[]{2, 3, 4, 5, 0, 1}, 0xFFFFFF, 0);
        assertNotNull(animation);
        assertEquals(2, animation.uniqueFramesPng().size());
        assertArrayEquals(new int[]{0, 1, 0, 1, 0}, animation.sequenceToUniqueIndex());
        assertArrayEquals(new int[]{100, 350, 250, 50, 50}, animation.frameTimesMs());
        assertEquals(List.of("icon", "icon_f01", "icon", "icon_f01", "icon"), animation.sequenceKeys("icon"));
        assertEquals(RED, image(animation, 0).getRGB(0, 0));
        assertEquals(BLUE, image(animation, 1).getRGB(0, 0));
    }

    @Test void identicalFramesAndInvalidPixelsDowngradeToStatic() throws IOException {
        assertNull(extractFromFrames(List.of(new int[]{RED}, new int[]{RED}), 1, 1,
                new int[]{0, 1, 0}, new int[]{1, 2, 3}, 0xFFFFFF, 0));
        assertNull(extractFromFrames(Arrays.asList(new int[]{RED}, null, new int[]{BLUE, RED}), 1, 1,
                new int[]{3, 1, 2, -1, 0}, new int[]{1, 1, 1, 1, 1}, 0xFFFFFF, 0));
    }

    @Test void limitsBothUniquePngsAndSequenceSteps() throws IOException {
        int count = MAX_SEQUENCE_LENGTH + 10;
        int[] steps = IntStream.range(0, count).toArray();
        int[] ticks = IntStream.generate(() -> 1).limit(count).toArray();
        var frames = IntStream.range(0, count).mapToObj(i -> new int[]{0xFF000000 | i}).toList();
        var unique = extractFromFrames(frames, 1, 1, steps, ticks, 0xFFFFFF, 0);
        assertNotNull(unique);
        assertEquals(MAX_UNIQUE_FRAMES, unique.uniqueFramesPng().size());
        assertEquals(MAX_UNIQUE_FRAMES, unique.frameTimesMs().length);
        assertEquals("base_f63", unique.frameKey("base", MAX_UNIQUE_FRAMES - 1));

        var alternating = extractFromFrames(PAIR, 1, 1, IntStream.of(steps).map(i -> i % 2).toArray(),
                ticks, 0xFFFFFF, 0);
        assertNotNull(alternating);
        assertEquals(2, alternating.uniqueFramesPng().size());
        assertEquals(MAX_SEQUENCE_LENGTH, alternating.sequenceToUniqueIndex().length);
    }

    @Test void scalesWithNearestNeighborsAndTintsRgbWithoutChangingAlpha() throws IOException {
        var animation = extractFromFrames(List.of(new int[]{0x80FFFFFF, 0xFF804020}, new int[]{RED, BLUE}),
                2, 1, new int[]{0, 1}, new int[]{1, 1}, 0x804020, 64);
        assertNotNull(animation);
        BufferedImage frame = image(animation, 0);
        assertEquals(64, frame.getWidth());
        assertEquals(64, frame.getHeight());
        assertEquals(0x80804020, frame.getRGB(31, 63));
        assertEquals(0xFF401004, frame.getRGB(32, 63));
    }

    @Test void aspectPngTintsRgbAndKeepsAlphaAndSharpPixelBoundaries() throws IOException {
        var original = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        original.setRGB(0, 0, 0x80FFFFFF);
        original.setRGB(1, 0, 0xFF804020);
        original.setRGB(0, 1, 0x00FFFFFF);
        original.setRGB(1, 1, 0x4080FF80);
        var result = ImageIO.read(new ByteArrayInputStream(tintedPng(original, 0x804020, 64)));
        assertEquals(64, result.getWidth());
        assertEquals(64, result.getHeight());
        assertEquals(0x80804020, result.getRGB(31, 31));
        assertEquals(0xFF401004, result.getRGB(32, 31));
        assertEquals(0x00804020, result.getRGB(31, 32));
        assertEquals(0x40404010, result.getRGB(32, 32));
    }

    @Test void compositesPassesInDrawOrderWithTheirOwnTimingAndReusesIdenticalFrames() throws IOException {
        int green = 0xFF00FF00;
        var base = Layer.still(pixel(RED));
        var middle = new Layer(List.of(new int[]{0}, new int[]{0x800000FF}),
                new int[]{0, 1}, new int[]{2, 3});
        var top = new Layer(List.of(new int[]{0}, new int[]{green}),
                new int[]{0, 1, 0}, new int[]{3, 1, 1});

        var animation = composite(List.of(base, middle, top), 1, 1);
        assertNotNull(animation);
        assertEquals(3, animation.uniqueFramesPng().size());
        assertArrayEquals(new int[]{0, 1, 2, 1}, animation.sequenceToUniqueIndex());
        assertArrayEquals(new int[]{100, 50, 50, 50}, animation.frameTimesMs());
        assertEquals(RED, image(animation, 0).getRGB(0, 0));
        assertEquals(0xFF7F0080, image(animation, 1).getRGB(0, 0));
        assertEquals(green, image(animation, 2).getRGB(0, 0));
    }

    @Test void fboSamplesMergeAdjacentDuplicatesAndReuseEarlierPngs() throws IOException {
        var animation = deduplicateFboFrames(List.of(pixel(RED), pixel(RED), pixel(BLUE), pixel(RED)),
                new int[]{48, 52, 60, 50});
        assertNotNull(animation);
        assertEquals(2, animation.uniqueFramesPng().size());
        assertArrayEquals(new int[]{0, 1, 0}, animation.sequenceToUniqueIndex());
        assertArrayEquals(new int[]{100, 60, 50}, animation.frameTimesMs());
        assertEquals(RED, image(animation, 0).getRGB(0, 0));
        assertEquals(BLUE, image(animation, 1).getRGB(0, 0));
        assertNull(deduplicateFboFrames(List.of(pixel(RED), pixel(RED)), new int[]{50, 50}));
    }

    @Test void compositesUntilAllPassesReturnToTheirInitialPhase() throws IOException {
        var bottom = new Layer(PAIR, new int[]{0, 1}, new int[]{2, 1});
        var top = new Layer(List.of(new int[]{0}, new int[]{0xFF00FF00}), new int[]{0, 1}, new int[]{1, 1});
        var animation = composite(List.of(bottom, top), 1, 1);
        assertNotNull(animation);
        assertArrayEquals(new int[]{0, 1, 2, 1, 0, 1}, animation.sequenceToUniqueIndex());
        assertArrayEquals(new int[]{50, 50, 50, 50, 50, 50}, animation.frameTimesMs());
        assertEquals(BLUE, image(animation, 2).getRGB(0, 0));
    }

    @Test void atlasMetadataSetsPlaybackOrderAndNativeFrameSize() throws Exception {
        var sprite = new TextureAtlasSprite("test:animated") {};
        sprite.setIconWidth(2);
        sprite.setIconHeight(1);
        var frames = new ArrayList<int[][]>();
        frames.add(new int[][]{{RED, RED}});
        frames.add(new int[][]{{BLUE, BLUE}});
        sprite.setFramesTextureData(frames);
        assertNull(extract(sprite, 0xFFFFFF, 0));
        var metadata = TextureAtlasSprite.class.getDeclaredField("animationMetadata");
        metadata.setAccessible(true);
        metadata.set(sprite, new AnimationMetadataSection(
                List.of(new AnimationFrame(1, 5), new AnimationFrame(0)), 2, 1, 3));
        var animation = extract(sprite, 0xFFFFFF, 0);
        assertNotNull(animation);
        assertArrayEquals(new int[]{250, 150}, animation.frameTimesMs());
        assertEquals(BLUE, image(animation, 0).getRGB(0, 0));
        assertEquals(2, image(animation, 0).getWidth());
        assertEquals(1, image(animation, 0).getHeight());

        metadata.set(sprite, new AnimationMetadataSection(List.of(), 2, 1, 4));
        var sequential = extract(sprite, 0xFFFFFF, 0);
        assertNotNull(sequential);
        assertArrayEquals(new int[]{200, 200}, sequential.frameTimesMs());
        assertEquals(RED, image(sequential, 0).getRGB(0, 0));
    }

    @Test void blockTextureKeysIncludeTimingAndSequence() throws IOException {
        var basic = extractFromFrames(PAIR, 1, 1, new int[]{0, 1}, new int[]{1, 2}, 0xFFFFFF, 0);
        var slower = extractFromFrames(PAIR, 1, 1, new int[]{0, 1}, new int[]{1, 3}, 0xFFFFFF, 0);
        var pingPong = extractFromFrames(PAIR, 1, 1, new int[]{0, 1, 0}, new int[]{1, 2, 1}, 0xFFFFFF, 0);
        String key = BlockModelCapturer.animatedTextureKey(basic);
        assertTrue(key.matches("b_[a-f0-9]{16}"));
        assertNotEquals(key, BlockModelCapturer.animatedTextureKey(slower));
        assertNotEquals(key, BlockModelCapturer.animatedTextureKey(pingPong));
    }

    private static BufferedImage image(ExtractedAnimation animation, int frame) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(animation.uniqueFramesPng().get(frame)));
    }

    private static BufferedImage pixel(int argb) {
        var result = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        result.setRGB(0, 0, argb);
        return result;
    }
}
