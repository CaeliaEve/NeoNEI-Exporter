package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnewhorizon.gtnhlib.client.renderer.cel.model.quad.ModelQuad;
import com.neonei.exporter.capture.BlockModelCapturer.SpriteIndex;
import com.neonei.exporter.capture.BlockModelCapturer.UvBounds;
import com.neonei.exporter.capture.StructureDomainCollector.Position;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportMode;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.data.IMetadataSection;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.neonei.exporter.capture.BlockModelCapturer.encodeQuad;
import static com.neonei.exporter.capture.BlockModelCapturer.firstFrame;
import static com.neonei.exporter.capture.BlockModelCapturer.quadCoordinates;
import static com.neonei.exporter.capture.BlockModelCapturer.rgba;
import static com.neonei.exporter.capture.BlockModelCapturer.sliceAtlas;
import static com.neonei.exporter.capture.StructureDomainCollector.summarizeBlocks;
import static org.junit.jupiter.api.Assertions.*;

class StructureVoxelsTest {
    private static final String TEXTURE = "b_0123456789abcdef";
    private static final UvBounds UV = new UvBounds(0.25f, 0.5f, 0.5f, 0.75f);

    @Test void normalizesAndSortsVoxelsWithStablePaletteIndices() throws Exception {
        var blocks = new LinkedHashMap<Position, String>();
        blocks.put(new Position(0, 64, 0), "test:z_controller@0");
        blocks.put(new Position(1, 63, 1), "test:casing@0");
        blocks.put(new Position(2, 63, -1), "test:casing@0");
        blocks.put(new Position(-1, 63, -1), "test:frame@0");
        blocks.put(new Position(-2, 62, -3), null);

        var summary = summarizeBlocks(blocks, p -> null);
        assertEquals(new JsonParser().parse("""
                {"dimensions":[5,3,5],"totalBlocks":5,"previewOk":true,
                 "blockCounts":[{"item":"test:casing@0","count":2},{"item":"test:frame@0","count":1},
                                {"item":"test:z_controller@0","count":1}],
                 "controllerPos":[2,2,3],"palette":["test:casing@0","test:frame@0","test:z_controller@0"],
                 "models":[null,null,null],
                 "voxels":[1,1,2,1, 4,1,2,0, 3,1,4,0, 2,2,3,2],"voxelsTruncated":false}
                """), summary);
        assertEquals(summary, summarizeBlocks(blocks.reversed(), p -> null));
    }

    @Test void controllerPositionDependsOnPlacementEvenWithoutAnItemKey() throws Exception {
        var absent = summarizeBlocks(Map.of(new Position(1, 63, 1), "test:casing@0"), p -> null);
        assertFalse(absent.has("controllerPos"));

        var unresolved = summarizeBlocks(Collections.singletonMap(new Position(0, 64, 0), null),
                p -> fail("Unresolved blocks do not have a model slot"));
        assertEquals(new JsonParser().parse("[0,0,0]"), unresolved.get("controllerPos"));
        assertEquals(0, unresolved.getAsJsonArray("palette").size());
        assertEquals(0, unresolved.getAsJsonArray("models").size());
        assertEquals(0, unresolved.getAsJsonArray("voxels").size());
        assertFalse(unresolved.get("voxelsTruncated").getAsBoolean());
    }

    @Test void emitsVoxelsAtTheLimitAndExcludesUnresolvedBlocksFromTheCap() throws Exception {
        var blocks = fullVoxelLayer();
        blocks.put(new Position(64, 65, 64), null);

        var summary = summarizeBlocks(blocks, p -> null);
        assertFalse(summary.get("voxelsTruncated").getAsBoolean());
        assertEquals(16385, summary.get("totalBlocks").getAsInt());
        assertEquals(new JsonParser().parse("[\"test:casing@0\"]"), summary.get("palette"));
        assertEquals(4 * 16384, summary.getAsJsonArray("voxels").size());
    }

    @Test void omitsVoxelPayloadAboveTheLimitAndKeepsFullSummary() throws Exception {
        var blocks = fullVoxelLayer();
        blocks.put(new Position(64, 65, 64), "test:frame@0");
        blocks.put(new Position(65, 66, 65), null);

        assertEquals(new JsonParser().parse("""
                {"dimensions":[130,3,130],"totalBlocks":16386,"previewOk":true,
                 "blockCounts":[{"item":"test:casing@0","count":16384},{"item":"test:frame@0","count":1}],
                 "controllerPos":[64,0,64],"voxelsTruncated":true}
                """), summarizeBlocks(blocks, p -> fail("Truncated structures must not capture any models")));
    }

    @Test void deduplicatesPaletteByItemAndModelWhileCountingByItem() throws Exception {
        Position west = new Position(-1, 64, 0);
        Position east = new Position(0, 64, 0);
        Position secondWest = new Position(1, 64, 0);
        Position otherItem = new Position(2, 64, 0);
        var blocks = new LinkedHashMap<Position, String>();
        blocks.put(east, "test:hatch@0");
        blocks.put(west, "test:hatch@0");
        blocks.put(otherItem, "test:hatch@1");
        blocks.put(secondWest, "test:hatch@0");
        String westModel = """
                [{"t":"b_0123456789abcdef","p":0,"q":[0,0,0,0,0, 0,0,1,1,0, 0,1,1,1,1, 0,1,0,0,1]}]
                """;
        String eastModel = """
                [{"t":"b_0123456789abcdef","p":0,"q":[1,0,1,0,0, 1,0,0,1,0, 1,1,0,1,1, 1,1,1,0,1]}]
                """;
        StructureDomainCollector.ModelAt models = p -> new JsonParser().parse(p.equals(east) ? eastModel : westModel)
                .getAsJsonArray();

        var summary = summarizeBlocks(blocks, models);
        assertEquals(new JsonParser().parse("[\"test:hatch@0\",\"test:hatch@0\",\"test:hatch@1\"]"),
                summary.get("palette"));
        assertEquals(new JsonParser().parse("[" + westModel + "," + eastModel + "," + westModel + "]"),
                summary.get("models"));
        assertEquals(new JsonParser().parse("[0,0,0,0, 1,0,0,1, 2,0,0,0, 3,0,0,2]"), summary.get("voxels"));
        assertEquals(new JsonParser().parse("""
                [{"item":"test:hatch@0","count":3},{"item":"test:hatch@1","count":1}]
                """), summary.get("blockCounts"));
        assertEquals(summary, summarizeBlocks(blocks.reversed(), models));
    }

    @Test void encodesMinecraftCoordinatesAndClampsSpriteLocalUvs() {
        ModelQuad quad = exampleQuad();
        JsonArray coordinates = quadCoordinates(quad, UV);
        assertEquals(new JsonParser().parse("""
                [0.12346,0.25,-0.75,0,0, 0.875,0.25,-0.75,1,0,
                 0.875,1.125,-0.75,1,1, 0.12346,1.125,-0.75,0.5,1]
                """), coordinates);
        var encoded = encodeQuad(quad, TEXTURE, 1, coordinates);
        assertEquals(TEXTURE, encoded.get("t").getAsString());
        assertEquals(1, encoded.get("p").getAsInt());
        assertEquals(coordinates, encoded.get("q"));
    }

    @Test void rejectsDegenerateAndNonFiniteQuads() {
        ModelQuad quad = exampleQuad();
        for (int i = 0; i < 4; i++) {
            quad.setX(i, i * 0.125f);
            quad.setY(i, i * 0.25f);
        }
        assertNull(quadCoordinates(quad, UV));

        ModelQuad invalid = exampleQuad();
        invalid.setTexU(0, Float.POSITIVE_INFINITY);
        assertNull(quadCoordinates(invalid, UV));
    }

    @Test void convertsNativeColorsToUnsignedRgba() {
        assertEquals(0xfe34567fL, rgba(0x7f5634fe, true));
        assertEquals(0xfe34567fL, rgba(0xfe34567f, false));
        assertEquals(0xffffffffL, rgba(-1, true));
        assertEquals(0L, rgba(0, false));
    }

    @Test void emitsUniformOrPerVertexColorAndOmitsOpaqueWhite() {
        ModelQuad quad = exampleQuad();
        JsonArray coordinates = quadCoordinates(quad, UV);
        for (int i = 0; i < 4; i++) quad.setColor(i, nativeRgba(-1));
        var white = encodeQuad(quad, TEXTURE, 0, coordinates);
        assertFalse(white.has("c"));
        assertFalse(white.has("vc"));

        for (int i = 0; i < 4; i++) quad.setColor(i, nativeRgba(0xffffff80));
        var uniform = encodeQuad(quad, TEXTURE, 0, coordinates);
        assertEquals(0xffffff80L, uniform.get("c").getAsLong());
        assertFalse(uniform.has("vc"));

        quad.setColor(0, nativeRgba(-1));
        quad.setColor(2, nativeRgba(0x01020300));
        var varied = encodeQuad(quad, TEXTURE, 0, coordinates);
        assertFalse(varied.has("c"));
        assertEquals(new JsonParser().parse("[4294967295,4294967168,16909056,4294967168]"), varied.get("vc"));
    }

    @Test void readsOnlyMipZeroOfTheFirstSpriteFrameWithAlpha() throws Exception {
        TextureAtlasSprite sprite = new TextureAtlasSprite("test:animated") {};
        sprite.setIconWidth(2);
        sprite.setIconHeight(2);
        int[] argb = {0x7f123456, 0xffedcba9, 0x00000000, 0x80102030};
        sprite.setFramesTextureData(List.of(new int[][]{argb, {0}}, new int[][]{{0, 0, 0, 0}}));
        var image = firstFrame(sprite, null, false, ignored -> fail("CPU frame should take precedence"));
        assertEquals(2, image.getWidth());
        assertEquals(2, image.getHeight());
        assertArrayEquals(argb, image.getRGB(0, 0, 2, 2, null, 0, 2));
    }

    @Test void exportsTheExactStitchedSpriteRectangleAsPng() throws Exception {
        ByteBuffer rgba = ByteBuffer.allocate(4 * 3 * 4);
        rgba.putInt((1 * 4 + 1) * 4, 0x12345660);
        rgba.putInt((1 * 4 + 2) * 4, 0xedcba9ff);
        rgba.putInt((1 * 4 + 3) * 4, 0x01020300);
        rgba.putInt((2 * 4 + 1) * 4, 0x0080ff01);
        rgba.putInt((2 * 4 + 2) * 4, 0x00ff00ff);
        rgba.putInt((2 * 4 + 3) * 4, 0x10203080);
        TextureAtlasSprite sprite = new TextureAtlasSprite("test:mcpatcher/ctm/coil/0") {};
        sprite.setIconWidth(3);
        sprite.setIconHeight(2);
        sprite.initSprite(4, 3, 1, 1, false);

        BufferedImage image = firstFrame(sprite, null, false, s -> sliceAtlas(rgba, 4, 3,
                s.getOriginX(), s.getOriginY(), s.getIconWidth(), s.getIconHeight()));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(3, decoded.getWidth());
        assertEquals(2, decoded.getHeight());
        assertArrayEquals(new int[]{0x60123456, 0xffedcba9, 0x00010203, 0x010080ff, 0xff00ff00, 0x80102030},
                decoded.getRGB(0, 0, 3, 2, null, 0, 3));

        assertThrows(IOException.class, () -> sliceAtlas(rgba, 4, 3, -1, 1, 3, 2));
        assertThrows(IOException.class, () -> sliceAtlas(rgba, 4, 3, 2, 1, 3, 2));
        assertThrows(IOException.class, () -> sliceAtlas(rgba, 4, 3, 1, 2, 3, 2));
        assertThrows(IOException.class, () -> sliceAtlas(rgba, 4, 3, Integer.MAX_VALUE, 1, 3, 2));
        assertThrows(IOException.class, () -> sliceAtlas(rgba, 4, 4, 1, 1, 3, 2));
    }

    @Test void fallsBackToTheActiveResourceAndCropsTheFirstSquareFrame() throws Exception {
        BufferedImage png = new BufferedImage(2, 4, BufferedImage.TYPE_INT_ARGB);
        png.setRGB(0, 0, 0x60123456);
        png.setRGB(1, 1, 0xffaabbcc);
        png.setRGB(0, 2, 0xff00ff00);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(png, "png", bytes));
        var resources = new IResourceManager() {
            @Override public Set<String> getResourceDomains() { return Set.of("test"); }
            @Override public List<IResource> getAllResources(ResourceLocation location) {
                return List.of(getResource(location));
            }
            @Override public IResource getResource(ResourceLocation location) {
                assertEquals(new ResourceLocation("test", "textures/blocks/machines/Coil.png"), location);
                return new IResource() {
                    @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes.toByteArray()); }
                    @Override public boolean hasMetadata() { return false; }
                    @Override public IMetadataSection getMetadata(String name) { return null; }
                };
            }
        };
        var image = firstFrame(new TextureAtlasSprite("test:machines/Coil") {}, resources, false, ignored -> null);
        assertEquals(2, image.getWidth());
        assertEquals(2, image.getHeight());
        assertEquals(0x60123456, image.getRGB(0, 0));
        assertEquals(0xffaabbcc, image.getRGB(1, 1));
    }

    @Test void resolvesSpritesThatShareABinAndIncludesMissingno() {
        TextureAtlasSprite left = atlasSprite("test:left", 64);
        TextureAtlasSprite right = atlasSprite("test:right", 80);
        TextureAtlasSprite missing = atlasSprite("missingno", 96);
        var index = new SpriteIndex(missing, List.of(left, right));
        ModelQuad quad = exampleQuad();
        useSpriteUvs(quad, right);
        assertSame(right, index.resolve(quad).sprite());
        useSpriteUvs(quad, missing);
        assertSame(missing, index.resolve(quad).sprite());
        quad.setSprite(left);
        assertSame(left, index.resolve(quad).sprite(), "Prefer the sprite supplied by the quad");
    }

    @Test void queuesBlockTexturesUntilWorkerFlush(@TempDir Path temp) throws Exception {
        Path dump = temp.resolve("dump");
        try (DumpWriter writer = new DumpWriter(dump, ExportMode.DATA, "en_US", new JsonObject())) {
            CaptureRows rows = new CaptureRows("en_US");
            rows.blockTexture(TEXTURE, new byte[]{0, 1, 2});
            Path archive = temp.resolve("dump.tmp/block_textures.tar");
            assertFalse(Files.exists(archive));
            rows.flush(writer);
            assertTrue(Files.exists(archive));
            writer.finish();
        }
        assertTrue(Files.exists(dump.resolve("block_textures.tar")));
    }

    private static TextureAtlasSprite atlasSprite(String name, int x) {
        TextureAtlasSprite sprite = new TextureAtlasSprite(name) {};
        sprite.setIconWidth(16);
        sprite.setIconHeight(16);
        sprite.initSprite(4096, 4096, x, 128, false);
        return sprite;
    }

    private static void useSpriteUvs(ModelQuad quad, TextureAtlasSprite sprite) {
        for (int i = 0; i < 4; i++) {
            quad.setTexU(i, i == 0 || i == 3 ? sprite.getMinU() : sprite.getMaxU());
            quad.setTexV(i, i < 2 ? sprite.getMinV() : sprite.getMaxV());
        }
    }

    private static int nativeRgba(int rgba) {
        return ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN ? Integer.reverseBytes(rgba) : rgba;
    }

    private static ModelQuad exampleQuad() {
        ModelQuad quad = new ModelQuad();
        float[] u = {0.249f, 0.501f, 0.5f, 0.375f};
        float[] v = {0.499f, 0.5f, 0.751f, 0.75f};
        for (int i = 0; i < 4; i++) {
            quad.setX(i, i == 0 || i == 3 ? 0.123456f : 0.875f);
            quad.setY(i, i < 2 ? 0.25f : 1.125f);
            quad.setZ(i, -0.75f);
            quad.setTexU(i, u[i]);
            quad.setTexV(i, v[i]);
        }
        return quad;
    }

    private static Map<Position, String> fullVoxelLayer() {
        Map<Position, String> blocks = new HashMap<>();
        for (int z = -64; z < 64; z++)
            for (int x = -64; x < 64; x++)
                blocks.put(new Position(x, 64, z), "test:casing@0");
        return blocks;
    }
}
