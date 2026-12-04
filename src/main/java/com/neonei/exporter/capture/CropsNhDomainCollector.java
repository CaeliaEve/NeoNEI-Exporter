package com.neonei.exporter.capture;

import codechicken.nei.ItemList;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.item.ItemStack;
import net.minecraft.util.StatCollector;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static com.neonei.exporter.capture.CaptureRows.object;
import static com.neonei.exporter.capture.NeiRecipeEnrichment.call;
import static com.neonei.exporter.capture.NeiRecipeEnrichment.field;

final class CropsNhDomainCollector {
    private static final String DOMAIN = "cropsnh_crops";
    private static final String MOD = "com.gtnewhorizon.cropsnh.";
    private static final String REGISTRIES = MOD + "farming.registries.";

    private record Registry(List<?> crops, Object mutations, Map<Object, Set<String>> pools,
                            java.lang.reflect.Method makeSeed, Object seedStats) {}

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        Registry registry = session.game(rows -> rows.attempt(DOMAIN, "cropsnh", -1, "registry",
                () -> registry(localeOnly, rows), null));
        if (registry == null) return;
        session.batches(DOMAIN, registry.crops.size(), localeOnly ? 128 : 16, (index, rows) -> {
            Object crop = registry.crops.get(index);
            String id = rows.attempt(DOMAIN, "cropsnh", index, "crop_id", () -> (String) call(crop, "getId"), null);
            if (id == null || id.isEmpty()) return;
            DomainRows.capture(rows, DOMAIN, id, index, localeOnly, () -> {
                String key = (String) call(crop, "getUnlocalizedName");
                return StatCollector.canTranslate(key) ? StatCollector.translateToLocal(key) : id;
            }, name -> record(registry, crop, id, name, index, rows));
        });
    }

    private static Registry registry(boolean localeOnly, CaptureRows rows) throws Exception {
        Object registry = Class.forName(REGISTRIES + "CropRegistry").getField("instance").get(null);
        List<?> crops = new ArrayList<>((Collection<?>) call(registry, "getAllInRegistrationOrder"));
        if (localeOnly) return new Registry(crops, null, Map.of(), null, null);
        Object mutations = rows.attempt(DOMAIN, "cropsnh", -1, "mutation_registry",
                () -> Class.forName(REGISTRIES + "MutationRegistry").getField("instance").get(null), null);
        Map<Object, Set<String>> pools = new IdentityHashMap<>();
        if (mutations != null) rows.attempt(DOMAIN, "cropsnh", -1, "mutation_pools", () -> {
            for (Object pool : (Collection<?>) call(mutations, "getMutationPools")) {
                rows.attempt(DOMAIN, "cropsnh", -1, "mutation_pool", () -> {
                    String key = (String) call(pool, "getUnlocalisedName");
                    for (Object member : (Collection<?>) call(pool, "getMembers"))
                        pools.computeIfAbsent(member, unused -> new TreeSet<>()).add(key);
                    return null;
                }, null);
            }
            return null;
        }, null);
        var seed = Class.forName(MOD + "api.ICropCard").getMethod("getSeedItem",
                Class.forName(MOD + "api.ISeedStats"));
        Object stats = Class.forName(MOD + "farming.SeedStats").getField("DEFAULT_ANALYZED").get(null);
        return new Registry(crops, mutations, pools, seed, stats);
    }

    private static JsonObject record(Registry registry, Object crop, String id, String name, int index,
                                     CaptureRows rows) throws Exception {
        Set<String> links = new TreeSet<>();
        String seed = rows.attempt(DOMAIN, id, index, "seed", () -> DomainRows.link(links,
                (ItemStack) registry.makeSeed.invoke(crop, registry.seedStats)), null);
        var alternateSeeds = itemKeys(call(crop, "getAlternateSeeds"), links, id, index, rows);
        var soils = itemKeys(neiSoils(crop, "getSoilsForNEI"), links, id, index, rows);
        var underblocks = itemKeys(neiSoils(crop, "getSubSoilsForNEI"), links, id, index, rows);
        String soilType = (String) call(call(crop, "getSoilTypes"), "getId");
        Set<String> tags = new TreeSet<>();
        for (Object tag : (Collection<?>) call(crop, "getLikedBiomeTags")) tags.add(((Enum<?>) tag).name());
        JsonArray requirements = new JsonArray();
        Integer minLight = null, maxLight = null;
        for (Object requirement : (Collection<?>) call(crop, "getGrowthRequirements")) {
            String type = requirement.getClass().getSimpleName();
            String description = rows.attempt(DOMAIN, id, index, "growth_requirement",
                    () -> (String) call(requirement, "getDescription"), type);
            requirements.add(object("type", type, "description", description));
            if (type.equals("MinLightLevelGrowthRequirement"))
                minLight = lightBound(minLight, (Integer) field(requirement, "minLightLevel"), true);
            if (type.equals("MaxLightLevelGrowthRequirement"))
                maxLight = lightBound(maxLight, (Integer) field(requirement, "maxLightLevel"), false);
        }
        List<JsonObject> orderedDrops = new ArrayList<>();
        for (var drop : ((Map<?, ?>) call(crop, "getDropTable")).entrySet()) {
            String key = rows.attempt(DOMAIN, id, index, "drop_stack",
                    () -> DomainRows.link(links, (ItemStack) drop.getKey()), null);
            if (key != null) orderedDrops.add(object("item", key, "chance", drop.getValue()));
        }
        orderedDrops.sort(Comparator.comparing((JsonObject drop) -> drop.get("item").getAsString())
                .thenComparingInt(drop -> drop.get("chance").getAsInt()));
        JsonArray drops = new JsonArray();
        orderedDrops.forEach(drops::add);
        JsonArray parents = rows.attempt(DOMAIN, id, index, "breeding", () -> parents(registry, crop), new JsonArray());
        var pools = DomainRows.strings(registry.pools.get(crop));
        String creator = (String) call(crop, "getCreator");
        var data = object("id", id, "creator", creator, "tier", call(crop, "getTier"),
                "attributes", DomainRows.strings(tags), "minLight", minLight, "maxLight", maxLight,
                "growthDuration", call(crop, "getGrowthDuration"), "minSeedBedTier", call(crop, "getMinSeedBedTier"),
                "dropMultiplier", call(crop, "getDropChance"), "seed", seed, "drops", drops,
                "alternateSeeds", alternateSeeds, "soilType", soilType, "soils", soils, "underblocks", underblocks,
                "requirements", requirements, "breedingParents", parents, "mutationPools", pools);
        String search = String.join(" ", id, name, "cropsnh", creator, tags.toString(), soilType,
                requirements.toString(), links.toString(), pools.toString());
        return DomainRows.record(DOMAIN, id, name, search, links, data);
    }

    static Integer lightBound(Integer current, Integer next, boolean minimum) {
        if (current == null) return next;
        if (next == null) return current;
        return minimum ? Math.max(current, next) : Math.min(current, next);
    }

    private static Object neiSoils(Object crop, String getter) throws Exception {
        var method = crop.getClass().getMethod(getter, boolean.class);
        method.setAccessible(true);
        return method.invoke(crop, true);
    }

    private static JsonArray itemKeys(Object value, Set<String> links, String id, int index, CaptureRows rows)
            throws Exception {
        Set<String> items = new TreeSet<>();
        if (value instanceof Collection<?> stacks) for (Object stack : stacks) {
            rows.attempt(DOMAIN, id, index, "linked_stack", () -> {
                if (!(stack instanceof ItemStack source)) return null;
                ItemStack safe = source.copy();
                ItemStack[] variants = StackSerializer.item(safe).meta() == OreDictionary.WILDCARD_VALUE
                        ? ItemList.expandPermutations(new ItemStack[]{safe}) : new ItemStack[]{safe};
                for (ItemStack variant : variants) {
                    String key = DomainRows.link(links, variant);
                    if (key != null) items.add(key);
                }
                return null;
            }, null);
        }
        return DomainRows.strings(items);
    }

    private static JsonArray parents(Registry registry, Object crop) throws Exception {
        JsonArray result = new JsonArray();
        if (registry.mutations == null) return result;
        var method = registry.mutations.getClass().getMethod("getDeterministicMutationsForCrop",
                registry.makeSeed.getDeclaringClass());
        if (method.invoke(registry.mutations, crop) instanceof Collection<?> mutations) {
            List<List<String>> groups = new ArrayList<>();
            for (Object mutation : mutations) {
                List<String> ids = new ArrayList<>();
                for (Object parent : (Collection<?>) call(mutation, "getParents")) ids.add((String) call(parent, "getId"));
                ids.sort(String::compareTo);
                groups.add(ids);
            }
            groups.sort(Comparator.comparing(ids -> String.join("\n", ids)));
            for (List<String> ids : groups) result.add(DomainRows.strings(ids));
        }
        return result;
    }
}
