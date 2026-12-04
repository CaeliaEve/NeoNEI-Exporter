package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.monster.EntitySkeleton;
import net.minecraft.item.ItemStack;
import net.minecraft.util.StatCollector;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static com.neonei.exporter.capture.CaptureRows.object;
import static com.neonei.exporter.capture.NeiRecipeEnrichment.call;
import static com.neonei.exporter.capture.NeiRecipeEnrichment.field;

final class MobsInfoDomainCollector {
    private static final String DOMAIN = "mobs_drops";
    private static final String API = "com.kuba6000.mobsinfo.api.";

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        var mobs = session.game(rows -> rows.attempt(DOMAIN, "mobsinfo", -1, "registry",
                MobsInfoDomainCollector::recipes, List.<Map.Entry<String, ?>>of()));
        session.batches(DOMAIN, mobs.size(), localeOnly ? 128 : 16, (index, rows) -> {
            var mob = mobs.get(index);
            String id = mob.getKey();
            Object recipe = mob.getValue();
            EntityLiving entity = rows.attempt(DOMAIN, id, index, "entity",
                    () -> (EntityLiving) field(recipe, "entity"), null);
            DomainRows.capture(rows, DOMAIN, id, index, localeOnly, () -> name(id, entity),
                    name -> record(id, name, recipe, entity, index, rows));
        });
    }

    @SuppressWarnings("unchecked")
    private static List<Map.Entry<String, ?>> recipes() throws ReflectiveOperationException {
        Object map = Class.forName(API + "MobRecipe").getField("MobNameToRecipeMap").get(null);
        return new ArrayList<>(new TreeMap<>((Map<String, ?>) map).entrySet());
    }

    private static String name(String id, EntityLiving entity) {
        if (entity == null) return id;
        if (entity instanceof EntitySkeleton skeleton && skeleton.getSkeletonType() == 1) {
            String vanilla = "entity.WitherSkeleton.name";
            String fallback = "mobsinfo.mobhandler.wither_skeleton_name";
            if (StatCollector.canTranslate(vanilla)) return StatCollector.translateToLocal(vanilla);
            if (StatCollector.canTranslate(fallback)) return StatCollector.translateToLocal(fallback);
        }
        String name = entity.getCommandSenderName();
        return name == null || name.startsWith("entity.") ? id : name;
    }

    static JsonObject record(String id, String name, Object recipe, EntityLiving entity, int index,
                                     CaptureRows rows) throws Exception {
        Set<String> links = new TreeSet<>();
        Set<String> always = new TreeSet<>();
        JsonArray drops = new JsonArray();
        StringBuilder search = new StringBuilder(id).append(' ').append(name).append(" mobsinfo");
        String mod = entity == null ? null : rows.attempt(DOMAIN, id, index, "mob_owner", () -> (String)
                Class.forName(API + "utils.ModUtils").getMethod("getModNameFromClassName", String.class)
                        .invoke(null, entity.getClass().getName()), null);
        if (mod != null) search.append(' ').append(mod);
        for (Object drop : (Collection<?>) field(recipe, "mOutputs")) {
            JsonObject data = rows.attempt(DOMAIN, id, index, "mob_drop",
                    () -> drop(drop, links, always, search, id, index, rows), null);
            if (data != null) drops.add(data);
        }
        Integer armor = entity == null ? null : rows.attempt(DOMAIN, id, index, "armor", entity::getTotalArmorValue, null);
        return DomainRows.record(DOMAIN, id, name, search.append(' ').append(links).toString(), links,
                object("entityName", field(recipe, "entityName"), "mod", mod, "maxHealth", field(recipe, "maxEntityHealth"),
                        "armor", armor, "isPeaceful", field(recipe, "isPeacefulAllowed"),
                        "isInfernal", field(recipe, "alwaysinfernal"), "infernalAllowed", field(recipe, "infernalityAllowed"),
                        "alwaysDrops", DomainRows.strings(always), "drops", drops));
    }

    private static JsonObject drop(Object source, Set<String> links, Set<String> always, StringBuilder search,
                                   String id, int index, CaptureRows rows) throws Exception {
        if (!(field(source, "stack") instanceof ItemStack stack)) return null;
        ItemStack safe = stack.copy();
        String key = StackSerializer.item(safe).key();
        String type = ((Enum<?>) field(source, "type")).name().toLowerCase(Locale.ROOT);
        int chance = (Integer) field(source, "chance");
        boolean lootable = (Boolean) field(source, "lootable");
        boolean playerOnly = (Boolean) field(source, "playerOnly");
        boolean variable = (Boolean) field(source, "variableChance");
        JsonArray conditions = new JsonArray();
        if (field(source, "chanceModifiers") instanceof Collection<?> modifiers) for (Object modifier : modifiers) {
            var tooltip = rows.attempt(DOMAIN, id, index, "drop_condition",
                    () -> modifierTooltip(modifier), List.of(modifier.getClass().getSimpleName()));
            addConditions(conditions, tooltip);
        }
        if (field(source, "additionalInfo") instanceof Collection<?> info)
            addConditions(conditions, info);
        links.add(key);
        if (chance == 10000 && !playerOnly && !variable && !type.equals("infernal")) always.add(key);
        String name = rows.attempt(DOMAIN, id, index, "drop_name", safe::getDisplayName, key);
        search.append(' ').append(name);
        // MobsInfo stores one amount per roll, with optional Looting and damage modifiers.
        return object("item", key, "type", type, "chance", chance, "lootable", lootable, "playerOnly", playerOnly,
                "minAmount", safe.stackSize, "maxAmount", safe.stackSize, "variableChance", variable,
                "specialConditions", conditions);
    }

    private static List<String> modifierTooltip(Object modifier) throws ReflectiveOperationException {
        var lines = new ArrayList<String>();
        Method tooltip;
        try {
            tooltip = modifier.getClass().getMethod("applyTooltip", List.class);
        } catch (NoSuchMethodException absent) {
            if (call(modifier, "getDescription") instanceof String description) lines.add(description);
            return lines;
        }
        tooltip.setAccessible(true);
        tooltip.invoke(modifier, lines);
        return lines;
    }

    private static void addConditions(JsonArray conditions, Collection<?> lines) {
        for (Object line : lines)
            if (line instanceof String text && !text.isBlank()) conditions.add(new JsonPrimitive(text));
    }
}
