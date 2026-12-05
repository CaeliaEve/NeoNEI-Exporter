package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.neonei.exporter.io.DumpWriter;
import com.neonei.exporter.job.ExportMode;
import forestry.api.arboriculture.EnumGermlingType;
import forestry.api.genetics.*;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.oredict.OreDictionary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import thaumcraft.api.aspects.Aspect;
import thaumcraft.api.aspects.AspectList;
import thaumcraft.api.research.ResearchItem;

import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

class P1CaptureTest {
    @Test void domainWireFormatPreservesDataAndUsesFallbackName() {
        var links = new TreeSet<>(List.of("z@0", "a@0", "z@0"));
        JsonObject row = DomainRows.record("test", "id", "", "search", links, CaptureRows.object("secret", false));
        assertEquals(new JsonParser().parse("""
                {"domain":"test","id":"id","name":"id","searchText":"search",
                 "linkedItems":["a@0","z@0"],"data":{"secret":false}}
                """), row);
        assertEquals("id", DomainRows.record("test", "id", null, "", links, new JsonObject()).get("name").getAsString());
        assertEquals(0, DomainRows.strings((String[]) null).size());
        assertEquals(new JsonParser().parse("[\"a\",\"b\"]"), DomainRows.strings(Arrays.asList("a", null, "b")));
    }

    @Test void domainColorsAndDuplicateIdsAreStable() {
        assertEquals("#123456", DomainRows.color(0xAB123456));
        assertEquals("#FFFFFF", DomainRows.color(-1));
        Map<String, Integer> ids = new HashMap<>();
        assertEquals("bee:a+b->c", DomainRows.unique("bee:a+b->c", ids));
        assertEquals("bee:a+b->c#2", DomainRows.unique("bee:a+b->c", ids));
        assertEquals("bee:a+b->c#3", DomainRows.unique("bee:a+b->c", ids));
        assertEquals("tree:a+b->c", DomainRows.unique("tree:a+b->c", ids));
    }

    @Test void domainLinksCopyBeforeSerialization() {
        List<ItemStack> copies = new ArrayList<>();
        ItemStack stack = new ItemStack(new Item());
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setString("original", "preserved");
        Set<String> links = new TreeSet<>();
        assertNull(DomainRows.link(links, null));
        assertEquals("test:item@0", DomainRows.link(links, stack, copy -> {
            copies.add(copy);
            copy.getTagCompound().setString("original", "changed");
            copy.stackSize = 40;
            return "test:item@0";
        }));
        assertEquals(1, copies.size());
        assertNotSame(stack, copies.get(0));
        assertEquals("preserved", stack.getTagCompound().getString("original"));
        assertEquals(1, stack.stackSize);
        assertEquals(Set.of("test:item@0"), links);
        assertThrows(IllegalArgumentException.class, () -> DomainRows.link(links, stack,
                copy -> { throw new IllegalArgumentException("unregistered item"); }));
        assertEquals(Set.of("test:item@0"), links);
    }

    @Test void tcHandlerClassificationMatchesInstalledHandlerNames() {
        Map<String, String> handlers = Map.of(
                "AlchemyRecipeHandler", "crucible", "InfusionRecipeHandler", "infusion",
                "arcaneworkbench.ShapedArcaneRecipeHandler", "arcane_shaped",
                "arcaneworkbench.ShapelessArcaneRecipeHandler", "arcane_shapeless",
                "arcaneworkbench.WandRecipeHandler", "wand");
        handlers.forEach((name, type) -> assertEquals(type, TcRecipeAdapter.type("com.gtnewhorizons.aspectrecipeindex.nei." + name)));
        assertNull(TcRecipeAdapter.type("example.InfusionRecipeHandler"));
        assertNull(TcRecipeAdapter.type("com.gtnewhorizons.aspectrecipeindex.nei.AspectCombinationHandler"));
    }

    @Test void tcReflectionFindsInheritedFieldsAndToleratesMissingCaches() throws Exception {
        class Parent { private final String research = "BASE"; }
        class Child extends Parent { private final int instability = 4; }
        assertEquals("BASE", NeiRecipeEnrichment.field(new Child(), "research"));
        assertEquals(4, NeiRecipeEnrichment.field(new Child(), "instability"));
        assertNull(NeiRecipeEnrichment.field(new Child(), "missing"));
        assertNull(NeiRecipeEnrichment.field(null, "researchItem"));
        RecipeRow row = new RecipeRow("tc", 0, "tc4");
        TcRecipeAdapter.enrich(new Child(), row);
        assertEquals("BASE", row.properties.get("research").getAsString());
        assertEquals(4, row.properties.get("instability").getAsInt());
        TcRecipeAdapter.enrich(new Object(), row);
        assertEquals("BASE", row.properties.get("research").getAsString());
    }

    @Test void tcEnrichmentCapturesAspectsAndPrerequisiteResearch() throws Exception {
        class Prerequisite { final ResearchItem researchItem = new ResearchItem("RESEARCH", "test"); }
        class Cached {
            final AspectList aspects = new AspectList().add(Aspect.AIR, 3).add(Aspect.FIRE, 7);
            final int instability = 2;
            final List<?> prereqs = Arrays.asList(null, new Prerequisite());
            final String research = "fallback";
        }
        RecipeRow row = new RecipeRow("tc", 0, "tc4");
        TcRecipeAdapter.enrich(new Cached(), row);
        assertEquals("RESEARCH", row.properties.get("research").getAsString());
        assertEquals(3, row.properties.getAsJsonObject("aspects").get(Aspect.AIR.getTag()).getAsInt());
        assertEquals(7, row.properties.getAsJsonObject("aspects").get(Aspect.FIRE.getTag()).getAsInt());
        assertEquals(2, row.properties.get("instability").getAsInt());
        assertTrue(ThaumcraftDomainCollector.aspectMap(null).isEmpty());
    }

    @Test void tcFiltersAspectDisplaysBeforeNumberingTheArcaneGrid() {
        Item real = new Item(), aspect = new Item();
        var topLeft = positioned(real, 47, 38);
        var bottomRight = positioned(real, 103, 92);
        var center = positioned(real, 75, 65);
        var display = positioned(aspect, 110, 122);
        var ingredients = List.of(display, topLeft, bottomRight, display, center);
        var filtered = TcRecipeAdapter.realIngredients(ingredients, stack -> !TcRecipeAdapter.isVirtualAspect(
                stack.getItem() == aspect ? "aspectrecipeindex:aspect" : "thaumcraft:ItemEssence"));
        assertEquals(List.of(topLeft, bottomRight, center), filtered);
        assertArrayEquals(new Integer[]{0, null, null, null, 2, null, null, null, 1}, TcRecipeAdapter.gridSlots(filtered));
        assertArrayEquals(new Integer[]{null, null, 0, null, null, null, null, 1, null},
                TcRecipeAdapter.gridSlots(List.of(positioned(real, 61, 6), positioned(real, 43, 42))));
        assertNull(TcRecipeAdapter.gridSlots(ingredients));
        assertNull(TcRecipeAdapter.gridSlots(List.of(center, center)));
        assertNull(TcRecipeAdapter.gridSlots(List.of(positioned(real, 47, 39))));
    }

    @Test void tcUsesOnlyRegisteredExactWildcardAndGroupedTags() {
        Item both = new Item(), groupedItem = new Item(), untagged = new Item();
        AspectList exact = new AspectList().add(Aspect.AIR, 2), wildcard = new AspectList().add(Aspect.FIRE, 3);
        AspectList group = new AspectList().add(Aspect.WATER, 4);
        Map<List<?>, AspectList> tags = Map.of(List.of(both, 3), exact,
                List.of(both, OreDictionary.WILDCARD_VALUE), wildcard, List.of(groupedItem, new int[]{7, 1}), group);
        var grouped = ThaumcraftDomainCollector.groupedTags(tags);
        assertSame(exact, ThaumcraftDomainCollector.registeredTags(tags, grouped, both, 3));
        assertSame(wildcard, ThaumcraftDomainCollector.registeredTags(tags, grouped, both, 42));
        assertSame(group, ThaumcraftDomainCollector.registeredTags(tags, grouped, groupedItem, 1));
        assertSame(group, ThaumcraftDomainCollector.registeredTags(tags, grouped, groupedItem, 7));
        assertNull(ThaumcraftDomainCollector.registeredTags(tags, grouped, untagged, 0));
    }

    enum Forms { FLOWER, SEED, POLLEN, NONE }
    @Test void geneticsMemberFormsIncludeFlowerStagesAndExcludeSentinels() {
        assertEquals(List.of(0, 1, 2), GeneticsDomainCollector.memberForms(Forms.FLOWER));
        assertEquals(List.of(EnumGermlingType.SAPLING.ordinal(), EnumGermlingType.POLLEN.ordinal()),
                GeneticsDomainCollector.memberForms(EnumGermlingType.SAPLING));
        assertTrue(GeneticsDomainCollector.memberForms(null).isEmpty());
        assertTrue(GeneticsDomainCollector.memberForms("unknown").isEmpty());
    }

    @Test void geneticsPrefersExactCatalogKeysAndCopiesMemberStacks() throws Exception {
        var stack = new ItemStack(new Item());
        var target = new ItemFluidCollector.IconTarget<>("i_pine", stack, null, "Forestry:sapling@0#catalog");
        IAlleleSpecies pine = allele("pine", "Pine");
        IGenome genome = stub(IGenome.class, Map.of("getPrimary", pine));
        IIndividual member = stub(IIndividual.class, Map.of("getGenome", genome));
        ISpeciesRoot root = ISpeciesRoot.class.cast(Proxy.newProxyInstance(ISpeciesRoot.class.getClassLoader(),
                new Class<?>[]{ISpeciesRoot.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "isMember" -> {
                        assertNotSame(stack, args[0]);
                        ((ItemStack) args[0]).stackSize = 4;
                        yield true;
                    }
                    case "getMember" -> {
                        assertNotSame(stack, args[0]);
                        assertEquals(1, ((ItemStack) args[0]).stackSize);
                        yield member;
                    }
                    default -> throw new AssertionError(method);
                }));
        Map<String, Set<String>> links = new HashMap<>();
        GeneticsDomainCollector.linkCatalogMember("tree", root, target, links);
        assertEquals(1, stack.stackSize);
        var preferred = GeneticsDomainCollector.preferredMemberLinks(links, "tree:pine", () -> fail("unexpected fallback"));
        assertEquals(Set.of(target.catalogKey()), preferred);
        preferred.add("Forestry:fruit@0");
        assertEquals(Set.of(target.catalogKey()), links.get("tree:pine"));
        assertEquals(Set.of("generated"), GeneticsDomainCollector.preferredMemberLinks(links, "tree:oak",
                () -> Set.of("generated")));
    }

    @Test void geneticsUsesTheRootsSpeciesChromosome() {
        IAlleleSpecies species = allele("bee", "Bee");
        IAllele[] template = {null, species};
        assertSame(species, GeneticsDomainCollector.speciesAllele(template, 1));
        assertThrows(IllegalArgumentException.class, () -> GeneticsDomainCollector.speciesAllele(template, 0));
        assertThrows(IllegalArgumentException.class, () -> GeneticsDomainCollector.speciesAllele(null, 0));
        assertThrows(IllegalArgumentException.class, () -> GeneticsDomainCollector.speciesAllele(template, 2));
    }

    @Test void mutationsPreserveParentsChanceConditionsAndDistinctLinks() {
        IAlleleSpecies a = allele("a", "Alpha"), b = allele("b", "Beta"), c = allele("c", "Child");
        IChromosomeType chromosome = stub(IChromosomeType.class, Map.of("ordinal", 1));
        ISpeciesRoot root = stub(ISpeciesRoot.class, Map.of("getKaryotypeKey", chromosome));
        IMutation mutation = stub(IMutation.class, Map.of("getAllele0", a, "getAllele1", b,
                "getTemplate", new IAllele[]{null, c}, "getBaseChance", 12.5f, "isSecret", true,
                "getSpecialConditions", List.of("Warm", "Moon")));
        Map<String, Set<String>> links = Map.of("a", Set.of("a@0", "shared@0"), "b", Set.of("shared@0"), "c", Set.of("c@0"));
        Map<String, Integer> ids = new HashMap<>();
        JsonObject row = GeneticsDomainCollector.mutationLabel("root", root, mutation, ids).record("root", mutation, links);
        assertEquals("root:a+b->c", row.get("id").getAsString());
        assertEquals("Alpha + Beta -> Child", row.get("name").getAsString());
        assertEquals(new JsonParser().parse("[\"a@0\",\"c@0\",\"shared@0\"]"), row.get("linkedItems"));
        JsonObject data = row.getAsJsonObject("data");
        assertEquals(12.5f, data.get("baseChance").getAsFloat());
        assertTrue(data.get("secret").getAsBoolean());
        assertEquals("Child", data.get("resultName").getAsString());
        assertEquals(2, data.getAsJsonArray("conditions").size());
        assertEquals("root:a+b->c#2", GeneticsDomainCollector.mutationLabel("root", root, mutation, ids).id());
    }

    @Test void previewBudgetRejectsCoordinatesDeadlineAndOperationOverrun() {
        long later = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
        for (int[] p : new int[][]{{-161, 64, 0}, {161, 64, 0}, {0, -1, 0}, {0, 225, 0},
                {0, 64, -161}, {0, 64, 161}}) {
            var budget = new StructureDomainCollector.PreviewBudget(later);
            assertBudget("radius", () -> budget.check(p[0], p[1], p[2]));
            assertBudget("radius", () -> budget.check(0, 64, 0));
        }
        var expired = new StructureDomainCollector.PreviewBudget(System.nanoTime() - 1);
        assertBudget("timeout", () -> expired.check(0, 64, 0));
        var budget = new StructureDomainCollector.PreviewBudget(later);
        for (int i = 0; i < StructureDomainCollector.PreviewBudget.MAX_OPERATIONS; i++) budget.check(160, 224, -160);
        assertBudget("operations", () -> budget.check(0, 64, 0));
        var blocks = new StructureDomainCollector.PreviewBudget(later);
        blocks.blocks(StructureDomainCollector.PreviewBudget.MAX_BLOCKS);
        assertBudget("blocks", () -> blocks.blocks(StructureDomainCollector.PreviewBudget.MAX_BLOCKS + 1));
        assertBudget("blocks", () -> blocks.check(0, 64, 0));
    }

    @Test void failedPreviewStillEmitsControllerAndDescription(@TempDir Path dir) throws Exception {
        Path output = dir.resolve("dump");
        try (DumpWriter writer = new DumpWriter(output, ExportMode.DATA, "en_US", new JsonObject())) {
            CaptureRows rows = new CaptureRows("en_US");
            JsonObject preview = rows.attempt("structures", "controller", 4, "preview",
                    () -> { throw new NoSuchMethodError("bad constructable"); }, StructureDomainCollector.failedPreview());
            preview.addProperty("mteId", 4);
            preview.add("description", DomainRows.strings(List.of("Three blocks wide")));
            rows.domain("structures", DomainRows.record("structures", "4", "Machine", "Machine",
                    Set.of("gt:machine@4"), preview));
            rows.flush(writer);
            assertEquals(1, writer.diagnosticsCount());
            writer.finish();
        }
        try (var input = new InputStreamReader(new GZIPInputStream(Files.newInputStream(output.resolve("domains/structures.jsonl.gz"))), StandardCharsets.UTF_8)) {
            JsonObject row = new JsonParser().parse(input).getAsJsonObject();
            assertEquals("gt:machine@4", row.getAsJsonArray("linkedItems").get(0).getAsString());
            JsonObject data = row.getAsJsonObject("data");
            assertFalse(data.get("previewOk").getAsBoolean());
            assertEquals("Three blocks wide", data.getAsJsonArray("description").get(0).getAsString());
            assertEquals(0, data.get("totalBlocks").getAsInt());
            assertEquals(new JsonParser().parse("[0,0,0]"), data.get("dimensions"));
        }
    }

    @Test void domainIsolationPropagatesCancellation() {
        assertThrows(CancellationException.class, () -> new CaptureRows("en_US").attempt("structures", "controller", 0,
                "preview", () -> { throw new CancellationException(); }, null));
    }

    @Test void domainLocalesUseTheSameWireIdentityInEveryExportMode(@TempDir Path dir) throws Exception {
        String id = "bee:a+b->c#2";
        var tooltip = DomainRows.strings(List.of("夜晚"));
        for (ExportMode mode : List.of(ExportMode.DATA, ExportMode.ALL, ExportMode.LOCALE)) {
            Path output = dir.resolve(mode.name());
            try (DumpWriter writer = new DumpWriter(output, mode, "zh_CN", new JsonObject())) {
                CaptureRows rows = new CaptureRows("zh_CN");
                if (mode == ExportMode.LOCALE) DomainRows.locale(rows, "genetics_mutations", id, "蜜蜂", tooltip);
                else DomainRows.emit(rows, DomainRows.record("genetics_mutations", id, "蜜蜂", "", Set.of(),
                        new JsonObject()), tooltip);
                rows.flush(writer);
                writer.finish();
            }
            assertEquals(mode != ExportMode.LOCALE, Files.exists(output.resolve("domains/genetics_mutations.jsonl.gz")));
            try (var input = new InputStreamReader(new GZIPInputStream(
                    Files.newInputStream(output.resolve("locales/zh_CN.jsonl.gz"))), StandardCharsets.UTF_8)) {
                assertEquals(CaptureRows.object("kind", "domain", "key", "genetics_mutations:" + id,
                        "name", "蜜蜂", "tooltip", tooltip), new JsonParser().parse(input));
            }
        }
    }

    private static IAlleleSpecies allele(String uid, String name) {
        return stub(IAlleleSpecies.class, Map.of("getUID", uid, "getName", name));
    }
    private static <T> T stub(Class<T> api, Map<String, Object> values) {
        return api.cast(Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, (proxy, method, args) -> {
            if (!values.containsKey(method.getName())) throw new AssertionError("Unexpected API call: " + method.getName());
            return values.get(method.getName());
        }));
    }

    static PositionedStack positioned(Item item, int x, int y) {
        return new PositionedStack(new ItemStack(item), x, y, false);
    }

    private static void assertBudget(String label, Runnable check) {
        assertEquals("Structure preview exceeded budget: " + label,
                assertThrows(IllegalStateException.class, check::run).getMessage());
    }
}
