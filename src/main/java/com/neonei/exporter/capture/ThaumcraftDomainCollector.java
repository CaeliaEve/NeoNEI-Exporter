package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.neonei.exporter.io.EntityKey;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.util.StatCollector;
import net.minecraftforge.oredict.OreDictionary;
import thaumcraft.api.ThaumcraftApi;
import thaumcraft.api.aspects.Aspect;
import thaumcraft.api.aspects.AspectList;
import thaumcraft.api.aspects.IEssentiaContainerItem;
import thaumcraft.api.crafting.CrucibleRecipe;
import thaumcraft.api.crafting.IArcaneRecipe;
import thaumcraft.api.crafting.InfusionRecipe;
import thaumcraft.api.research.ResearchCategories;
import thaumcraft.api.research.ResearchItem;
import thaumcraft.api.research.ResearchPage;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static com.neonei.exporter.capture.CaptureRows.object;

/** Loaded only after the caller has checked Loader.isModLoaded("Thaumcraft"). */
final class ThaumcraftDomainCollector {
    private static final String ASPECTS = "tc4_aspects", RESEARCH = "tc4_research";

    private static void collectItemAspects(CaptureSession session, ItemFluidCollector.CapturedCatalog catalog,
                                           Map<String, Set<String>> links) throws Exception {
        Map<List<?>, AspectList> grouped = session.game(rows -> groupedTags(ThaumcraftApi.objectTags));
        // Registry lookups are cheap; keep the normal tick deadline without a low per-tick item ceiling.
        session.batches("tc4_item_aspects", catalog.items().size(), 4096, (index, rows) ->
                rows.attempt(ASPECTS, "Thaumcraft", index, "item_aspects", () -> {
                    var target = catalog.items().get(index);
                    if (target.catalogKey() == null) return null;
                    ItemStack safe = target.value().copy();
                    Item item = safe.getItem();
                    String key = target.catalogKey();
                    linkAspects(links, key, registeredTags(ThaumcraftApi.objectTags, grouped, item, safe.getItemDamage()));
                    if (item instanceof IEssentiaContainerItem container)
                        linkAspects(links, key, container.getAspects(safe.copy()));
                    return null;
                }, null));
    }

    void collect(CaptureSession session, ItemFluidCollector.CapturedCatalog catalog, boolean localeOnly)
            throws Exception {
        Map<String, Set<String>> links = new TreeMap<>();
        if (!localeOnly) collectItemAspects(session, catalog, links);
        List<Aspect> aspects = session.game(rows -> rows.attempt(ASPECTS, "Thaumcraft", -1, "registry",
                () -> new ArrayList<>(new TreeMap<>(Aspect.aspects).values()), Collections.emptyList()));
        session.batches(ASPECTS, aspects.size(), 128, (index, rows) ->
            rows.attempt(ASPECTS, "Thaumcraft", index, "aspect", () -> {
                Aspect a = aspects.get(index);
                String tag = a.getTag();
                String description = a.getLocalizedDescription();
                // getName only capitalizes the tag. The tc.aspect.<tag> key is the translated label.
                String name = StatCollector.canTranslate("tc.aspect." + tag) ? description : a.getName();
                JsonArray tooltip = DomainRows.strings(new String[]{description});
                if (localeOnly) {
                    DomainRows.locale(rows, ASPECTS, tag, name, tooltip);
                    return null;
                }
                Set<String> items = links.getOrDefault(tag, Collections.emptySet());
                List<String> components = new ArrayList<>();
                if (a.getComponents() != null) for (Aspect c : a.getComponents()) if (c != null) components.add(c.getTag());
                JsonObject payload = object("tag", tag, "color", DomainRows.color(a.getColor()), "primal", a.isPrimal(),
                        "components", DomainRows.strings(components), "description", description,
                        "itemCount", items.size());
                String iconKey = rows.attempt(ASPECTS, tag, index, "aspect_icon", () -> aspectIcon(a, rows), null);
                if (iconKey != null) payload.addProperty("iconKey", iconKey);
                DomainRows.emit(rows, DomainRows.record(ASPECTS, tag, name,
                        tag + " " + name + " " + description + " " + String.join(" ", components), items, payload),
                        tooltip);
                return null;
            }, null));
        List<ResearchItem> research = session.game(rows -> rows.attempt(RESEARCH, "Thaumcraft", -1, "registry", () -> {
            List<ResearchItem> result = new ArrayList<>();
            for (var category : new TreeMap<>(ResearchCategories.researchCategories).entrySet()) {
                rows.attempt(RESEARCH, category.getKey(), -1, "category", () -> {
                    result.addAll(new TreeMap<>(category.getValue().research).values());
                    return null;
                }, null);
            }
            return result;
        }, Collections.emptyList()));
        session.batches(RESEARCH, research.size(), localeOnly ? 512 : 32, (index, rows) ->
            rows.attempt(RESEARCH, "Thaumcraft", index, "research", () -> {
                ResearchItem r = research.get(index);
                String name = r.getName(), text = r.getText();
                JsonArray tooltip = DomainRows.strings(new String[]{text});
                if (localeOnly) DomainRows.locale(rows, RESEARCH, r.key, name, tooltip);
                else DomainRows.emit(rows, research(r, name, text, rows), tooltip);
                return null;
            }, null));
    }

    private static String aspectIcon(Aspect aspect, CaptureRows rows) throws IOException {
        var location = aspect.getImage();
        Minecraft mc = Minecraft.getMinecraft();
        if (location == null || mc == null || mc.getResourceManager() == null) return null;
        byte[] png;
        try (var in = mc.getResourceManager().getResource(location).getInputStream()) {
            var image = ImageIO.read(in);
            if (image == null) throw new IOException("Unreadable aspect icon: " + location);
            png = SpriteAnimationExtractor.tintedPng(image, aspect.getColor(), 64);
        }
        String key = EntityKey.blockTextureKey(png);
        rows.blockTexture(key, png);
        return key;
    }

    // Thaumcraft also allows object tags registered against an array of metadata values.
    static Map<List<?>, AspectList> groupedTags(Map<?, AspectList> registry) {
        Map<List<?>, AspectList> result = new HashMap<>();
        registry.forEach((rawKey, aspects) -> {
            if (rawKey instanceof List<?> key && key.size() == 2
                    && key.get(0) instanceof Item item && key.get(1) instanceof int[] metas)
                for (int meta : metas) result.putIfAbsent(List.of(item, meta), aspects);
        });
        return result;
    }

    static AspectList registeredTags(Map<?, AspectList> registry, Map<List<?>, AspectList> grouped,
                                     Item item, int meta) {
        var exact = List.of(item, meta);
        AspectList aspects = registry.get(exact);
        if (aspects == null && meta != OreDictionary.WILDCARD_VALUE)
            aspects = registry.get(List.of(item, OreDictionary.WILDCARD_VALUE));
        return aspects == null ? grouped.get(exact) : aspects;
    }

    private static void linkAspects(Map<String, Set<String>> links, String key, AspectList aspects) {
        if (aspects != null) for (Aspect aspect : aspects.getAspects()) {
            if (aspect != null && aspects.getAmount(aspect) > 0)
                links.computeIfAbsent(aspect.getTag(), ignored -> new TreeSet<>()).add(key);
        }
    }

    private static JsonObject research(ResearchItem r, String name, String text, CaptureRows rows) throws Exception {
        Set<String> links = new TreeSet<>();
        rows.attempt(RESEARCH, r.key, -1, "icon", () -> DomainRows.link(links, r.icon_item), null);
        ResearchPage[] pages = r.getPages();
        if (pages != null) for (int i = 0; i < pages.length; i++) {
            ResearchPage page = pages[i];
            rows.attempt(RESEARCH, r.key, i, "page_output", () -> {
                if (page != null) {
                    DomainRows.link(links, page.recipeOutput);
                    outputs(page.recipe, links, rows, r.key);
                }
                return null;
            }, null);
        }
        JsonArray aspects = new JsonArray();
        for (var a : aspectMap(r.tags).entrySet()) aspects.add(object("tag", a.getKey(), "amount", a.getValue()));
        return DomainRows.record(RESEARCH, r.key, name, r.key + " " + name + " " + r.category + " "
                + text, links, object("key", r.key, "category", r.category,
                "categoryName", ResearchCategories.getCategoryName(r.category), "parents", DomainRows.strings(r.parents),
                "parentsHidden", DomainRows.strings(r.parentsHidden), "siblings", DomainRows.strings(r.siblings),
                "complexity", r.getComplexity(), "stub", r.isStub(), "special", r.isSpecial(), "hidden", r.isHidden(),
                "autoUnlock", r.isAutoUnlock(), "virtual", r.isVirtual(), "secondary", r.isSecondary(),
                "aspects", aspects, "pageCount", pages == null ? 0 : pages.length));
    }

    private static void outputs(Object recipe, Set<String> links, CaptureRows rows, String key) throws Exception {
        Iterable<?> entries = recipe instanceof Object[] a ? java.util.Arrays.asList(a)
                : recipe instanceof Iterable<?> list ? list : Collections.singletonList(recipe);
        int i = 0;
        for (Object entry : entries) rows.attempt(RESEARCH, key, i++, "recipe_output", () -> {
            Object output = entry instanceof IRecipe r ? r.getRecipeOutput()
                    : entry instanceof IArcaneRecipe r ? r.getRecipeOutput()
                    : entry instanceof CrucibleRecipe r ? r.getRecipeOutput()
                    : entry instanceof InfusionRecipe r ? r.getRecipeOutput() : null;
            if (output instanceof ItemStack stack) DomainRows.link(links, stack);
            return null;
        }, null);
    }

    static Map<String, Integer> aspectMap(AspectList list) {
        Map<String, Integer> result = new TreeMap<>();
        if (list != null) for (Aspect aspect : list.getAspects())
            if (aspect != null) result.put(aspect.getTag(), list.getAmount(aspect));
        return result;
    }
}
