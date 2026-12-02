package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.enums.OreMixes;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.common.WorldgenGTOreLayer;
import net.minecraft.util.StatCollector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static com.neonei.exporter.capture.CaptureRows.object;

/** Uses the GTNH 2.9.2 registry, including its per-dimension height overrides. */
final class GtOreVeinCollector {
    private static final String DOMAIN = "gt_oreveins";

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        List<WorldgenGTOreLayer> veins = session.game(rows -> rows.attempt(DOMAIN, "gregtech", -1, "registry", () -> {
            List<WorldgenGTOreLayer> result = new ArrayList<>(WorldgenGTOreLayer.sList);
            result.sort(Comparator.comparing(vein -> vein.mWorldGenName));
            return result;
        }, Collections.emptyList()));
        session.batches(DOMAIN, veins.size(), localeOnly ? 256 : 32, (index, rows) ->
                rows.attempt(DOMAIN, "gregtech", index, "ore_vein", () -> {
                    WorldgenGTOreLayer vein = veins.get(index);
                    String id = vein.mWorldGenName;
                    String name = rows.attempt(DOMAIN, id, index, "localized_name", () -> localizedName(vein), id);
                    JsonArray tooltip = new JsonArray();
                    if (localeOnly) DomainRows.locale(rows, DOMAIN, id, name, tooltip);
                    else DomainRows.emit(rows, vein(vein, name, rows), tooltip);
                    return null;
                }, null));
    }

    private static String localizedName(WorldgenGTOreLayer vein) {
        String id = vein.mWorldGenName;
        for (OreMixes mix : OreMixes.values())
            if (id.equals(mix.oreMixBuilder.oreMixName)) return mix.oreMixBuilder.getLocalizedName();
        if (StatCollector.canTranslate(id)) return StatCollector.translateToLocal(id);
        return vein.mPrimary == null ? id : vein.mPrimary.getLocalizedName();
    }

    private static JsonObject vein(WorldgenGTOreLayer vein, String name, CaptureRows rows) throws Exception {
        String id = vein.mWorldGenName;
        Set<String> links = new TreeSet<>();
        JsonObject primary = material(vein.mPrimary, links, rows, id, 0);
        JsonObject secondary = material(vein.mSecondary, links, rows, id, 1);
        JsonObject between = material(vein.mBetween, links, rows, id, 2);
        JsonObject sporadic = material(vein.mSporadic, links, rows, id, 3);
        JsonArray dimensions = new JsonArray();
        Set<String> allowed = new TreeSet<>(vein.getAllowedDimensions());
        for (String dimension : allowed)
            dimensions.add(object("id", dimension, "minY", vein.getMinY(dimension), "maxY", vein.getMaxY(dimension)));
        return DomainRows.record(DOMAIN, id, name, id + " " + name + " " + allowed + " "
                        + primary + " " + secondary + " " + between + " " + sporadic, links,
                object("minY", vein.getMinY(""), "maxY", vein.getMaxY(""), "weight", vein.mWeight,
                        "density", vein.mDensity, "size", vein.mSize, "enabled", vein.mEnabled,
                        "dimensions", dimensions, "primary", primary, "secondary", secondary,
                        "between", between, "sporadic", sporadic));
    }

    private static JsonObject material(IOreMaterial material, Set<String> links, CaptureRows rows, String id, int slot)
            throws Exception {
        if (material == null) return null;
        return rows.attempt(DOMAIN, id, slot, "ore_material", () -> {
            String item = rows.attempt(DOMAIN, id, slot, "ore_stack",
                    () -> DomainRows.link(links, material.getPart(OrePrefixes.ore, 1)), null);
            if (item == null) item = rows.attempt(DOMAIN, id, slot, "material_stack",
                    () -> DomainRows.link(links, material.getPart(OrePrefixes.dust, 1)), null);
            return object("id", material.getInternalName(), "name", material.getLocalizedName(), "item", item);
        }, null);
    }
}
