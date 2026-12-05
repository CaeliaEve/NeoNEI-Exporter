package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.common.WorldgenGTOreSmallPieces;
import net.minecraft.util.StatCollector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static com.neonei.exporter.capture.CaptureRows.object;

final class GtSmallOreCollector {
    private static final String DOMAIN = "gt_small_ores";

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        List<WorldgenGTOreSmallPieces> ores = session.game(rows -> rows.attempt(DOMAIN, "gregtech", -1, "registry", () -> {
            List<WorldgenGTOreSmallPieces> result = new ArrayList<>(WorldgenGTOreSmallPieces.sList);
            result.sort(Comparator.comparing(ore -> ore.mWorldGenName));
            return result;
        }, List.of()));
        session.batches(DOMAIN, ores.size(), localeOnly ? 256 : 32, (index, rows) ->
                capture(ores.get(index), index, localeOnly, rows));
    }

    static void capture(WorldgenGTOreSmallPieces ore, int index, boolean localeOnly, CaptureRows rows)
            throws Exception {
        String id = ore.mWorldGenName;
        DomainRows.capture(rows, DOMAIN, id, index, localeOnly, () -> {
            String key = ore.getName();
            if (StatCollector.canTranslate(key)) return StatCollector.translateToLocal(key);
            IOreMaterial material = ore.getMaterial();
            return material == null ? id : material.getLocalizedName();
        }, name -> {
            Set<String> links = new TreeSet<>();
            return record(ore, name, links, material(ore.getMaterial(), links, id, index, rows));
        });
    }

    static JsonObject record(WorldgenGTOreSmallPieces ore, String name, Set<String> links, JsonObject material) {
        String id = ore.mWorldGenName;
        JsonArray dimensions = new JsonArray();
        Set<String> allowed = new TreeSet<>(ore.getAllowedDimensions());
        for (String dimension : allowed)
            dimensions.add(object("id", dimension, "minY", ore.getMinY(dimension), "maxY", ore.getMaxY(dimension)));
        return DomainRows.record(DOMAIN, id, name, id + " " + name + " " + allowed + " " + material, links,
                object("minY", ore.mMinY, "maxY", ore.mMaxY, "amount", ore.mAmount, "weight", ore.getWeight(),
                        "density", ore.getDensity(), "biome", ore.mBiome, "enabled", ore.mEnabled,
                        "generatesBigOre", ore.generatesBigOre(), "dimensions", dimensions, "material", material));
    }

    private static JsonObject material(IOreMaterial material, Set<String> links, String id, int index, CaptureRows rows)
            throws Exception {
        if (material == null) return null;
        String smallOre = part(material, OrePrefixes.oreSmall, links, id, index, rows);
        String ore = part(material, OrePrefixes.ore, links, id, index, rows);
        return object("id", material.getInternalName(), "name", material.getLocalizedName(),
                "ore", ore == null ? smallOre : ore, "dust", part(material, OrePrefixes.dust, links, id, index, rows),
                "gem", part(material, OrePrefixes.gem, links, id, index, rows));
    }

    private static String part(IOreMaterial material, OrePrefixes prefix, Set<String> links, String id, int index,
                               CaptureRows rows) throws Exception {
        return rows.attempt(DOMAIN, id, index, prefix.name(), () -> DomainRows.link(links, material.getPart(prefix, 1)),
                null);
    }
}
