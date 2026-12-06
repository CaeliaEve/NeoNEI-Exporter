package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnewhorizon.gtnhlib.client.renderer.cel.model.quad.ModelQuad;
import com.neonei.exporter.capture.BlockModelCapturer.SpriteIndex;
import com.neonei.exporter.capture.BlockModelCapturer.TesrVertex;
import com.neonei.exporter.capture.BlockModelCapturer.UvBounds;
import com.neonei.exporter.capture.StructureDomainCollector.ChannelBounds;
import com.neonei.exporter.capture.StructureDomainCollector.Position;
import com.neonei.exporter.capture.StructureDomainCollector.PreviewBudget;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportMode;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.data.IMetadataSection;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.util.ForgeDirection;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static com.neonei.exporter.capture.BlockModelCapturer.FULL_TEXTURE_UV;
import static com.neonei.exporter.capture.BlockModelCapturer.encodeQuad;
import static com.neonei.exporter.capture.BlockModelCapturer.firstFrame;
import static com.neonei.exporter.capture.BlockModelCapturer.quadCoordinates;
import static com.neonei.exporter.capture.BlockModelCapturer.rgba;
import static com.neonei.exporter.capture.BlockModelCapturer.sliceAtlas;
import static com.neonei.exporter.capture.BlockModelCapturer.tesrQuad;
import static com.neonei.exporter.capture.BlockModelCapturer.transformTesrVertex;
import static com.neonei.exporter.capture.StructureDomainCollector.addBuilderMetadata;
import static com.neonei.exporter.capture.StructureDomainCollector.sampleTiers;
import static com.neonei.exporter.capture.StructureDomainCollector.snapshot;
import static com.neonei.exporter.capture.StructureDomainCollector.summarizeBlocks;
import static com.neonei.exporter.capture.StructureDomainCollector.summarizeVariants;
import static org.junit.jupiter.api.Assertions.*;

class StructureVoxelsTest {
    private static final String TEXTURE = "b_0123456789abcdef";
    private static final UvBounds UV = new UvBounds(0.25f, 0.5f, 0.5f, 0.75f);
    private static final float[] IDENTITY = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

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

    @Test void emitsVoxelsAtTheLimitAndCountsUnresolvedBlocksTowardTheCap() throws Exception {
        var blocks = fullVoxelLayer();
        var summary = summarizeBlocks(blocks, p -> null);
        assertFalse(summary.get("voxelsTruncated").getAsBoolean());
        assertEquals(16384, summary.get("totalBlocks").getAsInt());
        assertEquals(new JsonParser().parse("[\"test:casing@0\"]"), summary.get("palette"));
        assertEquals(4 * 16384, summary.getAsJsonArray("voxels").size());

        blocks.put(new Position(64, 65, 64), null);
        var over = summarizeBlocks(blocks, p -> fail("Total blocks exceed the voxel cap"));
        assertEquals(16385, over.get("totalBlocks").getAsInt());
        assertEquals(summary.get("blockCounts"), over.get("blockCounts"));
        assertTrue(over.get("voxelsTruncated").getAsBoolean());
        assertFalse(over.has("voxels"));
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

    @Test void samplesAllTiersUpToSixtyFourAndEvenlyAboveTheCap() {
        assertArrayEquals(new int[]{1}, sampleTiers(0));
        assertArrayEquals(new int[]{1}, sampleTiers(1));
        assertArrayEquals(new int[]{1, 2}, sampleTiers(2));
        assertArrayEquals(new int[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14}, sampleTiers(14));
        int[] full64 = sampleTiers(64);
        assertEquals(64, full64.length);
        assertEquals(1, full64[0]);
        assertEquals(64, full64[63]);
        int[] capped = sampleTiers(Integer.MAX_VALUE);
        assertEquals(64, capped.length);
        assertEquals(1, capped[0]);
        assertEquals(Integer.MAX_VALUE, capped[63]);
        for (int i = 1; i < capped.length; i++) assertTrue(capped[i] > capped[i - 1]);
    }

    @Test void sharesPaletteAndModelsWhilePreservingTierOneIndicesAndLinkingNewMaterials() throws Exception {
        var parser = new JsonParser();
        var controller = new Position(0, 64, 0);
        var west = new Position(-1, 64, 0);
        var north = new Position(0, 64, -1);
        var base = new LinkedHashMap<Position, String>();
        base.put(controller, "test:controller@0");
        base.put(west, "test:z_coil@0");
        var upgraded = Map.of(controller, "test:controller@0", west, "test:z_coil@0", north, "test:a_glass@0");
        var controllerModel = parser.parse("[{\"t\":\"controller\"}]").getAsJsonArray();
        var coilModel = parser.parse("[{\"t\":\"coil\"}]").getAsJsonArray();
        var glassModel = parser.parse("[{\"t\":\"glass\"}]").getAsJsonArray();
        StructureDomainCollector.ModelAt models = p ->
                p.equals(controller) ? controllerModel : p.equals(west) ? coilModel : glassModel;
        var first = snapshot(base, models);
        var higher = snapshot(upgraded, models);
        var links = new LinkedHashSet<String>();
        var summary = summarizeVariants(first,
                Map.of(2, snapshot(base.reversed(), models), 6, higher, 9, snapshot(upgraded, models)), links);
        var single = summarizeBlocks(base, models);

        for (String field : List.of("dimensions", "totalBlocks", "controllerPos", "blockCounts", "voxels",
                "previewOk", "voxelsTruncated")) {
            assertEquals(single.get(field), summary.get(field), field);
        }
        assertEquals(parser.parse("[\"test:controller@0\",\"test:z_coil@0\",\"test:a_glass@0\"]"),
                summary.get("palette"));
        assertEquals(parser.parse("[[{\"t\":\"controller\"}],[{\"t\":\"coil\"}],[{\"t\":\"glass\"}]]"),
                summary.get("models"));
        assertEquals(parser.parse("""
                [{"tier":1,"dimensions":[2,1,1],"totalBlocks":2,"controllerPos":[1,0,0],
                  "blockCounts":[{"item":"test:controller@0","count":1},{"item":"test:z_coil@0","count":1}],
                  "voxels":[0,0,0,1, 1,0,0,0]},
                 {"tier":6,"dimensions":[2,1,2],"totalBlocks":3,"controllerPos":[1,0,1],
                  "blockCounts":[{"item":"test:a_glass@0","count":1},{"item":"test:controller@0","count":1},
                                 {"item":"test:z_coil@0","count":1}],
                  "voxels":[1,0,0,2, 0,0,1,1, 1,0,1,0]}]
                """), summary.get("variants"));
        assertEquals(Set.of("test:controller@0", "test:z_coil@0", "test:a_glass@0"), links);
    }

    @Test void keepsModelChangesEvenWhenTheItemAndPositionStayTheSame() throws Exception {
        var blocks = Map.of(new Position(0, 64, 0), "test:hatch@0");
        var parser = new JsonParser();
        var first = snapshot(blocks, p -> parser.parse("[{\"t\":\"north\"}]").getAsJsonArray());
        var other = snapshot(blocks, p -> parser.parse("[{\"t\":\"south\"}]").getAsJsonArray());
        var summary = summarizeVariants(first, Map.of(2, other), new LinkedHashSet<>());
        assertEquals(parser.parse("[\"test:hatch@0\",\"test:hatch@0\"]"), summary.get("palette"));
        assertEquals(parser.parse("[[{\"t\":\"north\"}],[{\"t\":\"south\"}]]"), summary.get("models"));
        assertEquals(parser.parse("[0,0,0,1]"),
                summary.getAsJsonArray("variants").get(1).getAsJsonObject().get("voxels"));
    }

    @Test void omitsVariantsWhenAllHigherTiersMatchOrExceedTheVoxelCap() throws Exception {
        var blocks = Map.of(new Position(0, 64, 0), "test:controller@0");
        var first = snapshot(blocks, p -> null);
        var large = fullVoxelLayer();
        large.put(new Position(120, 64, 0), "test:large_only@0");
        var truncated = snapshot(large, p -> fail("Truncated tiers must not capture models"));
        var links = new LinkedHashSet<String>();
        var summary = summarizeVariants(first, Map.of(2, snapshot(blocks, p -> null), 3, truncated), links);

        assertEquals(summarizeBlocks(blocks, p -> null), summary);
        assertFalse(summary.has("variants"));
        assertEquals(Set.of("test:controller@0"), links);

        links.clear();
        var largeSummary = summarizeVariants(truncated, Map.of(2, first), links);
        assertTrue(largeSummary.get("previewOk").getAsBoolean());
        assertTrue(largeSummary.get("voxelsTruncated").getAsBoolean());
        assertEquals(16385, largeSummary.get("totalBlocks").getAsInt());
        assertEquals(new JsonParser().parse("[185,1,128]"), largeSummary.get("dimensions"));
        for (String field : List.of("voxels", "palette", "models", "variants")) assertFalse(largeSummary.has(field));
        assertEquals(Set.of("test:casing@0", "test:large_only@0"), links);
    }

    @Test void previewBudgetAcceptsMegastructureOffsetsAndStillRejectsOutOfRangeAccess() {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
        var budget = new PreviewBudget(deadline);
        budget.check(120, 64, 0);
        budget.check(160, 224, -160);
        assertEquals("Structure preview exceeded budget: radius",
                assertThrows(IllegalStateException.class, () -> budget.check(161, 64, 0)).getMessage());
        assertThrows(IllegalStateException.class, () -> budget.check(0, 64, 0), "The failed budget stays failed");

        var blockBudget = new PreviewBudget(deadline);
        blockBudget.blocks(131072);
        assertTrue(assertThrows(IllegalStateException.class, () -> blockBudget.blocks(131073))
                .getMessage().endsWith("blocks"));
        var operationBudget = new PreviewBudget(deadline);
        for (int i = 0; i < 1_500_000; i++) operationBudget.check(0, 64, 0);
        assertTrue(assertThrows(IllegalStateException.class, () -> operationBudget.check(0, 64, 0))
                .getMessage().endsWith("operations"));
        assertTrue(assertThrows(IllegalStateException.class, () -> new PreviewBudget(System.nanoTime()).work())
                .getMessage().endsWith("timeout"));
    }

    @Test void formatsBuilderMetadataEvenForFailedPreviews() {
        var parser = new JsonParser();
        var gt = StructureDomainCollector.failedPreview();
        addBuilderMetadata(gt, ForgeDirection.SOUTH, 14,
                Map.of("glass", new ChannelBounds(1, 5), "coil", new ChannelBounds(0, 13)));
        assertEquals(parser.parse("""
                {"dimensions":[0,0,0],"totalBlocks":0,"blockCounts":[],"previewOk":false,
                 "controllerFacing":"SOUTH","maxTier":14,
                 "channels":[{"name":"coil","min":0,"max":13},{"name":"glass","min":1,"max":5}]}
                """), gt);
        var structureLib = new JsonObject();
        addBuilderMetadata(structureLib, ForgeDirection.NORTH, 0, Map.of());
        assertEquals(parser.parse("{\"controllerFacing\":\"NORTH\",\"maxTier\":1,\"channels\":[]}"), structureLib);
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

    @Test void transformsTesrVerticesWithTheColumnMajorModelview() {
        float[] matrix = {
                0, 0, -2, 0,
                0, 0.5f, 0, 0,
                1, 0, 0, 0,
                0.25f, 0.125f, 0.75f, 1
        };
        assertArrayEquals(new double[]{0.75, 0.375, 0.25},
                transformTesrVertex(matrix, 0.25, 0.5, 0.5), 1e-9);
        matrix[11] = 2;
        assertArrayEquals(new double[]{0.375, 0.1875, 0.125},
                transformTesrVertex(matrix, 0.25, 0.5, 0.5), 1e-9);
    }

    @Test void convertsATesrTriangleToAQuadByRepeatingItsLastVertex() {
        var vertices = List.of(
                new TesrVertex(0, 0, 0, 0, 0, null),
                new TesrVertex(1, 0, 0, 1, 0, null),
                new TesrVertex(0, 1, 0, 0, 1, nativeRgba(0x12345678)));
        ModelQuad quad = tesrQuad(vertices, IDENTITY, nativeRgba(0xffffffff));
        JsonArray coordinates = quadCoordinates(quad, FULL_TEXTURE_UV);
        assertEquals(new JsonParser().parse("[0,0,0,0,0, 1,0,0,1,0, 0,1,0,0,1, 0,1,0,0,1]"),
                coordinates);
        assertEquals(new JsonParser().parse("[4294967295,4294967295,305419896,305419896]"),
                encodeQuad(quad, TEXTURE, 1, coordinates).get("vc"));
    }

    @Test void filtersTesrPrimitivesByTransformedBoundsAndArea() {
        var a = new TesrVertex(-4, 0, 0, 0, 0, null);
        var b = new TesrVertex(5, 0, 0, 1, 0, null);
        var c = new TesrVertex(0, 1, 0, 0, 1, null);
        assertNotNull(quadCoordinates(tesrQuad(List.of(a, b, c), IDENTITY, -1), FULL_TEXTURE_UV));

        float[] translated = IDENTITY.clone();
        translated[12] = 0.125f;
        assertNull(tesrQuad(List.of(a, b, c), translated, -1));
        translated[12] = -0.125f;
        assertNull(tesrQuad(List.of(a, b, c), translated, -1));
        assertNull(tesrQuad(List.of(a, b, new TesrVertex(0, 1, Double.NaN, 0, 1, null)), IDENTITY, -1));
        assertNull(tesrQuad(List.of(a, b, new TesrVertex(0, 1, 0, 0, Double.POSITIVE_INFINITY, null)), IDENTITY, -1));
        assertNull(quadCoordinates(tesrQuad(List.of(a, b, a), IDENTITY, -1), FULL_TEXTURE_UV));
    }

    @Test void normalizesTesrUvsAgainstTheSpriteOrWholeTexture() {
        var vertices = List.of(
                new TesrVertex(0, 0, 0, -0.125, 0.5, null),
                new TesrVertex(1, 0, 0, 0.5, 0.625, null),
                new TesrVertex(1, 1, 0, 1.25, 0.75, null),
                new TesrVertex(0, 1, 0, 0.375, 1.25, null));
        ModelQuad quad = tesrQuad(vertices, IDENTITY, -1);
        var parser = new JsonParser();
        assertEquals(parser.parse("[0,0,0,0,0.5, 1,0,0,0.5,0.625, 1,1,0,1,0.75, 0,1,0,0.375,1]"),
                quadCoordinates(quad, FULL_TEXTURE_UV));
        assertEquals(parser.parse("[0,0,0,0,0, 1,0,0,1,0.5, 1,1,0,1,1, 0,1,0,0.5,1]"),
                quadCoordinates(quad, UV));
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
