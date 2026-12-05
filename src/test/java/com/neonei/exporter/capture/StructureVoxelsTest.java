package com.neonei.exporter.capture;

import com.google.gson.JsonParser;
import com.neonei.exporter.capture.StructureDomainCollector.Position;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.neonei.exporter.capture.StructureDomainCollector.summarizeBlocks;
import static org.junit.jupiter.api.Assertions.*;

class StructureVoxelsTest {
    @Test void normalizesAndSortsVoxelsWithStablePaletteIndices() {
        var blocks = new LinkedHashMap<Position, String>();
        blocks.put(new Position(0, 64, 0), "test:z_controller@0");
        blocks.put(new Position(1, 63, 1), "test:casing@0");
        blocks.put(new Position(2, 63, -1), "test:casing@0");
        blocks.put(new Position(-1, 63, -1), "test:frame@0");
        blocks.put(new Position(-2, 62, -3), null);

        var summary = summarizeBlocks(blocks);
        assertEquals(new JsonParser().parse("""
                {"dimensions":[5,3,5],"totalBlocks":5,"previewOk":true,
                 "blockCounts":[{"item":"test:casing@0","count":2},{"item":"test:frame@0","count":1},
                                {"item":"test:z_controller@0","count":1}],
                 "controllerPos":[2,2,3],"palette":["test:casing@0","test:frame@0","test:z_controller@0"],
                 "voxels":[1,1,2,1, 4,1,2,0, 3,1,4,0, 2,2,3,2],"voxelsTruncated":false}
                """), summary);
        assertEquals(summary, summarizeBlocks(blocks.reversed()));
    }

    @Test void controllerPositionDependsOnPlacementEvenWithoutAnItemKey() {
        var absent = summarizeBlocks(Map.of(new Position(1, 63, 1), "test:casing@0"));
        assertFalse(absent.has("controllerPos"));

        var unresolved = summarizeBlocks(Collections.singletonMap(new Position(0, 64, 0), null));
        assertEquals(new JsonParser().parse("[0,0,0]"), unresolved.get("controllerPos"));
        assertEquals(0, unresolved.getAsJsonArray("palette").size());
        assertEquals(0, unresolved.getAsJsonArray("voxels").size());
        assertFalse(unresolved.get("voxelsTruncated").getAsBoolean());
    }

    @Test void emitsVoxelsAtTheLimitAndExcludesUnresolvedBlocksFromTheCap() {
        var blocks = fullVoxelLayer();
        blocks.put(new Position(64, 65, 64), null);

        var summary = summarizeBlocks(blocks);
        assertFalse(summary.get("voxelsTruncated").getAsBoolean());
        assertEquals(16385, summary.get("totalBlocks").getAsInt());
        assertEquals(new JsonParser().parse("[\"test:casing@0\"]"), summary.get("palette"));
        assertEquals(4 * 16384, summary.getAsJsonArray("voxels").size());
    }

    @Test void omitsVoxelPayloadAboveTheLimitAndKeepsFullSummary() {
        var blocks = fullVoxelLayer();
        blocks.put(new Position(64, 65, 64), "test:frame@0");
        blocks.put(new Position(65, 66, 65), null);

        assertEquals(new JsonParser().parse("""
                {"dimensions":[130,3,130],"totalBlocks":16386,"previewOk":true,
                 "blockCounts":[{"item":"test:casing@0","count":16384},{"item":"test:frame@0","count":1}],
                 "controllerPos":[64,0,64],"voxelsTruncated":true}
                """), summarizeBlocks(blocks));
    }

    private static Map<Position, String> fullVoxelLayer() {
        Map<Position, String> blocks = new HashMap<>();
        for (int z = -64; z < 64; z++)
            for (int x = -64; x < 64; x++)
                blocks.put(new Position(x, 64, z), "test:casing@0");
        return blocks;
    }
}
