package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import forestry.api.apiculture.IAlleleBeeSpecies;
import forestry.api.arboriculture.ITree;
import forestry.api.genetics.*;
import forestry.api.lepidopterology.IAlleleButterflySpecies;
import net.minecraft.item.ItemStack;

import java.util.*;
import java.util.concurrent.Callable;

import static com.neonei.exporter.capture.CaptureRows.object;

/** All registered roots include addon species without linking to addon implementation classes. */
final class GeneticsDomainCollector {
    private static final String SPECIES = "genetics_species", MUTATIONS = "genetics_mutations";

    void collect(CaptureSession session, ItemFluidCollector.CapturedCatalog catalog, boolean localeOnly)
            throws Exception {
        Map<String, ISpeciesRoot> roots = session.game(rows -> rows.attempt(SPECIES, "Forestry", -1, "roots",
                () -> new TreeMap<>(AlleleManager.alleleRegistry.getSpeciesRoot()), Collections.emptyMap()));
        Map<String, Set<String>> catalogSpeciesLinks = new HashMap<>();
        if (!localeOnly) session.batches("genetics_catalog_links", catalog.items().size(), 1024, (index, rows) -> {
            var target = catalog.items().get(index);
            for (var root : roots.entrySet()) rows.attempt(SPECIES, root.getKey(), index, "catalog_member", () -> {
                linkCatalogMember(root.getKey(), root.getValue(), target, catalogSpeciesLinks);
                return null;
            }, null);
        });
        for (var entry : roots.entrySet()) {
            String uid = entry.getKey();
            ISpeciesRoot root = entry.getValue();
            Map<String, Set<String>> speciesLinks = new TreeMap<>();
            List<IAllele[]> templates = session.game(rows -> rows.attempt(SPECIES, uid, -1, "templates",
                    () -> new ArrayList<>(new TreeMap<>(root.getGenomeTemplates()).values()), Collections.emptyList()));
            session.batches(SPECIES, templates.size(), localeOnly ? 512 : 32, (index, rows) ->
                rows.attempt(SPECIES, uid, index, "species", () -> {
                    IAllele[] template = templates.get(index);
                    IAlleleSpecies allele = speciesAllele(template, root.getKaryotypeKey().ordinal());
                    JsonArray tooltip = new JsonArray();
                    if (localeOnly) DomainRows.locale(rows, SPECIES, uid + ":" + allele.getUID(),
                            allele.getName(), tooltip);
                    else DomainRows.emit(rows, species(uid, root, template, allele, catalogSpeciesLinks,
                            speciesLinks, rows), tooltip);
                    return null;
                }, null));
            List<IMutation> mutations = session.game(rows -> rows.attempt(MUTATIONS, uid, -1, "mutations",
                    () -> new ArrayList<>(root.getMutations(false)), Collections.emptyList()));
            Map<String, Integer> ids = new HashMap<>();
            session.batches(MUTATIONS, mutations.size(), localeOnly ? 512 : 32, (index, rows) ->
                rows.attempt(MUTATIONS, uid, index, "mutation", () -> {
                    IMutation mutation = mutations.get(index);
                    MutationLabel label = mutationLabel(uid, root, mutation, ids);
                    if (localeOnly) DomainRows.locale(rows, MUTATIONS, label.id(), label.name(), label.conditions());
                    else DomainRows.emit(rows, label.record(uid, mutation, speciesLinks), label.conditions());
                    return null;
                }, null));
        }
    }

    static void linkCatalogMember(String rootUid, ISpeciesRoot root, ItemFluidCollector.IconTarget<ItemStack> target,
                                  Map<String, Set<String>> links) {
        if (target.catalogKey() == null || !root.isMember(target.value().copy())) return;
        IIndividual member = root.getMember(target.value().copy());
        IGenome genome = member == null ? null : member.getGenome();
        IAlleleSpecies primary = genome == null ? null : genome.getPrimary();
        if (primary != null)
            links.computeIfAbsent(rootUid + ":" + primary.getUID(), ignored -> new TreeSet<>()).add(target.catalogKey());
    }

    private static JsonObject species(String rootUid, ISpeciesRoot root, IAllele[] template, IAlleleSpecies allele,
                                     Map<String, Set<String>> catalogSpeciesLinks,
                                     Map<String, Set<String>> speciesLinks, CaptureRows rows) throws Exception {
        String uid = allele.getUID(), id = rootUid + ":" + uid;
        IIndividual member = rows.attempt(SPECIES, id, -1, "individual",
                () -> root.templateAsIndividual(template.clone()), null);
        Set<String> links = preferredMemberLinks(catalogSpeciesLinks, id, () -> rows.attempt(
                SPECIES, id, -1, "members", () -> fallbackMembers(root, member, rows, id), Collections.emptySet()));
        JsonArray products = new JsonArray(), specialties = new JsonArray();
        rows.attempt(SPECIES, id, -1, "products", () -> {
            if (allele instanceof IAlleleBeeSpecies bee) {
                products(bee.getProductChances(), products, links, rows, id);
                products(bee.getSpecialtyChances(), specialties, links, rows, id);
            } else if (allele instanceof IAlleleButterflySpecies butterfly) {
                products(butterfly.getButterflyLoot(), products, links, rows, id);
                products(butterfly.getCaterpillarLoot(), specialties, links, rows, id);
            } else if (member instanceof ITree tree) {
                products(tree.copy().getProduceList(), products, links, rows, id);
                products(tree.copy().getSpecialtyList(), specialties, links, rows, id);
            }
            return null;
        }, null);
        speciesLinks.put(uid, links);
        IClassification branch = allele.getBranch();
        String name = allele.getName();
        return DomainRows.record(SPECIES, id, name, rootUid + " " + uid + " " + name + " "
                        + allele.getBinomial() + " " + (branch == null ? "" : branch.getName()), links,
                object("root", rootUid, "uid", uid, "binomial", allele.getBinomial(),
                        "branch", branch == null ? null : branch.getUID(), "authority", allele.getAuthority(),
                        "complexity", allele.getComplexity(), "dominant", allele.isDominant(), "secret", allele.isSecret(),
                        "temperature", String.valueOf(allele.getTemperature()), "humidity", String.valueOf(allele.getHumidity()),
                        "primaryColor", DomainRows.color(allele.getIconColour(0)),
                        "secondaryColor", DomainRows.color(allele.getIconColour(1)),
                        "products", products, "specialties", specialties));
    }

    static Set<String> preferredMemberLinks(Map<String, Set<String>> catalog, String id,
                                             Callable<Set<String>> fallback) throws Exception {
        Set<String> known = catalog.get(id);
        return new TreeSet<>(known != null ? known : fallback.call());
    }

    private static Set<String> fallbackMembers(ISpeciesRoot root, IIndividual member, CaptureRows rows, String id)
            throws Exception {
        Set<String> links = new TreeSet<>();
        if (member != null) {
            ItemStack first = root.getMemberStack(member.copy(), 0);
            DomainRows.link(links, first);
            Object type = first == null ? null : root.getType(first.copy());
            // Botany's getType returns null; its stages are exposed by getStageType instead.
            if (type == null && first != null) try {
                type = root.getClass().getMethod("getStageType", ItemStack.class).invoke(root, first.copy());
            } catch (NoSuchMethodException absent) { /* Unknown roots still retain their first form. */ }
            for (int form : memberForms(type)) {
                if (form == 0) continue;
                rows.attempt(SPECIES, id, form, "member_stack",
                        () -> DomainRows.link(links, root.getMemberStack(member.copy(), form)), null);
            }
        }
        return links;
    }

    static IAlleleSpecies speciesAllele(IAllele[] template, int chromosome) {
        if (template == null || chromosome < 0 || chromosome >= template.length
                || !(template[chromosome] instanceof IAlleleSpecies))
            throw new IllegalArgumentException("Missing species chromosome");
        return (IAlleleSpecies) template[chromosome];
    }

    static List<Integer> memberForms(Object type) {
        List<Integer> result = new ArrayList<>();
        if (type instanceof Enum<?> form) for (Object constant : form.getDeclaringClass().getEnumConstants()) {
            Enum<?> value = (Enum<?>) constant;
            switch (value.name()) {
                case "NONE", "BLOSSOM", "GERMLING" -> { }
                default -> result.add(value.ordinal());
            }
        }
        return result;
    }

    private static void products(ItemStack[] stacks, JsonArray out, Set<String> links, CaptureRows rows, String id)
            throws Exception {
        if (stacks != null) for (ItemStack stack : stacks) product(stack, null, out, links, rows, id);
    }

    private static void products(Map<ItemStack, Float> stacks, JsonArray out, Set<String> links, CaptureRows rows, String id)
            throws Exception {
        if (stacks != null) for (var entry : stacks.entrySet())
            product(entry.getKey(), entry.getValue(), out, links, rows, id);
    }

    private static void product(ItemStack stack, Float chance, JsonArray out, Set<String> links,
                                CaptureRows rows, String id) throws Exception {
        rows.attempt(SPECIES, id, out.size(), "product_stack", () -> {
            String key = DomainRows.link(links, stack);
            if (key != null) out.add(object("item", key, "chance", chance));
            return null;
        }, null);
    }

    static MutationLabel mutationLabel(String rootUid, ISpeciesRoot root, IMutation mutation, Map<String, Integer> ids) {
        IAlleleSpecies a = mutation.getAllele0(), b = mutation.getAllele1();
        IAlleleSpecies result = speciesAllele(mutation.getTemplate(), root.getKaryotypeKey().ordinal());
        String id = DomainRows.unique(rootUid + ":" + a.getUID() + "+" + b.getUID() + "->" + result.getUID(), ids);
        return new MutationLabel(id, a.getUID(), b.getUID(), result.getUID(), a.getName(), b.getName(), result.getName(),
                DomainRows.strings(mutation.getSpecialConditions()));
    }

    record MutationLabel(String id, String parent0, String parent1, String result,
                         String parent0Name, String parent1Name, String resultName, JsonArray conditions) {
        String name() { return parent0Name + " + " + parent1Name + " -> " + resultName; }

        JsonObject record(String rootUid, IMutation mutation, Map<String, Set<String>> speciesLinks) {
            Set<String> links = new TreeSet<>();
            for (String species : Arrays.asList(parent0, parent1, result))
                links.addAll(speciesLinks.getOrDefault(species, Collections.emptySet()));
            return DomainRows.record(MUTATIONS, id, name(), id + " " + name() + " " + conditions, links,
                    object("root", rootUid, "parent0", parent0, "parent1", parent1, "result", result,
                            "parent0Name", parent0Name, "parent1Name", parent1Name, "resultName", resultName,
                            "baseChance", mutation.getBaseChance(), "secret", mutation.isSecret(), "conditions", conditions));
        }
    }
}
