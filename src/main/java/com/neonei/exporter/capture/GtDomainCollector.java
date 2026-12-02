package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import cpw.mods.fml.common.Loader;
import gregtech.api.enums.GTValues;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.objects.MaterialStack;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static com.neonei.exporter.capture.CaptureRows.object;

final class GtDomainCollector {
    private static final String MATERIALS = "gt_materials";
    private static final String CIRCUITS = "gt_circuits";

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        MaterialsCapture.collect(session, localeOnly);
        if (Loader.isModLoaded("neicustomdiagram")) collectCircuits(session, localeOnly);
    }

    // Keep direct GT references out of the entry point used when GregTech is absent.
    private static final class MaterialsCapture {
        private static void collect(CaptureSession session, boolean localeOnly) throws Exception {
            List<Materials> materials = session.game(rows -> rows.attempt(MATERIALS, "gregtech", -1,
                    "material_registry", () -> new ArrayList<>(Materials.getAll()), Collections.emptyList()));
            session.batches(MATERIALS, materials.size(), localeOnly ? 512 : 32, (index, rows) -> {
                Materials material = materials.get(index);
                String id = material == null ? "gregtech" : material.mName;
                rows.attempt(MATERIALS, id, index, "material_capture", () -> {
                    String name = material.getLocalizedName(); // IOreMaterial translates Material.<lowercase ID>.
                    if (name == null || name.isEmpty() || name.equals(material.getLocalizedNameKey()))
                        name = material.mDefaultLocalName;
                    if (name == null || name.isEmpty()) name = id;
                    String formula = material.getChemicalFormula();
                    JsonArray tooltip = DomainRows.strings(new String[]{formula});
                    if (localeOnly) DomainRows.locale(rows, MATERIALS, id, name, tooltip);
                    else DomainRows.emit(rows, material(material, id, name, formula), tooltip);
                    return null;
                }, null);
            });
        }

        private static JsonObject material(Materials material, String id, String name, String formula) {
            short[] color = material.mRGBa;
            JsonArray components = new JsonArray();
            if (material.mMaterialList != null) for (MaterialStack component : material.mMaterialList) {
                if (component != null && component.mMaterial != null) {
                    components.add(object("material", component.mMaterial.mName, "amount", component.mAmount));
                }
            }
            JsonArray links = new JsonArray();
            JsonObject forms = new JsonObject();
            for (OrePrefixes prefix : OrePrefixes.VALUES) {
                if (!prefix.isMaterialBased()) continue;
                ItemStack stack = GTOreDictUnificator.get(prefix, material, 1L);
                if (stack != null) form(links, forms, prefix.name(), StackSerializer.item(stack.copy()).key());
            }
            fluid(links, forms, "fluid", material.getFluid(1));
            fluid(links, forms, "gas", material.getGas(1));
            fluid(links, forms, "solid", material.getSolid(1));
            fluid(links, forms, "molten", material.getMolten(1));
            fluid(links, forms, "plasma", material.getPlasma(1));
            String hex = color != null && color.length >= 3 ? colorHex(color[0], color[1], color[2]) : "#FFFFFF";
            return domain(MATERIALS, id, name, id + " " + name + " " + (formula == null ? "" : formula),
                    links, object("formula", formula, "color", hex,
                            "components", components, "forms", forms));
        }

        private static void fluid(JsonArray links, JsonObject forms, String kind, FluidStack stack) {
            if (stack != null) form(links, forms, kind, StackSerializer.fluid(stack.copy()).key());
        }

        private static void form(JsonArray links, JsonObject forms, String form, String key) {
            links.add(new JsonPrimitive(key));
            forms.addProperty(form, key);
        }
    }

    private static void collectCircuits(CaptureSession session, boolean localeOnly) throws Exception {
        Circuits definitions = session.game(rows -> rows.attempt(CIRCUITS, "neicustomdiagram", -1,
                "circuit_api", () -> Circuits.load(rows), null));
        if (definitions == null) return;
        session.batches(CIRCUITS, definitions.families().size(), localeOnly ? 128 : 16, (index, rows) ->
                rows.attempt(CIRCUITS, "neicustomdiagram", index, "circuit_capture", () -> {
                    definitions.emit(index, rows, localeOnly);
                    return null;
                }, null));
    }

    private record CircuitFamily(String kind, List<?> boards, List<?> steps, Integer startTier) {}

    private record Circuits(List<CircuitFamily> families, Method stack) {
        private static final String PACKAGE = "com.github.dcysteine.neicustomdiagram.";
        private static final String CIRCUIT_PACKAGE = PACKAGE + "generators.gregtech5.circuits.";

        static Circuits load(CaptureRows rows) throws Exception {
            Class<?> type = Class.forName(CIRCUIT_PACKAGE + "CircuitLineHandler");
            var constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            Object instance = constructor.newInstance();
            accessible(type, "initialize").invoke(instance);
            Class<?> line = Class.forName(CIRCUIT_PACKAGE + "CircuitLine");
            Method boards = accessible(line, "boards");
            Method steps = accessible(line, "circuits");
            Method tier = accessible(line, "startTier");
            List<CircuitFamily> families = new ArrayList<>();
            for (String method : new String[]{"circuitLines", "individualCircuits"}) {
                String kind = method.equals("circuitLines") ? "line" : "individual";
                for (Object family : (List<?>) accessible(type, method).invoke(instance)) {
                    families.add(new CircuitFamily(kind, (List<?>) boards.invoke(family), (List<?>) steps.invoke(family),
                            (Integer) tier.invoke(family)));
                }
            }
            for (Object group : (List<?>) accessible(type, "circuitParts").invoke(instance)) {
                families.add(new CircuitFamily("parts", Collections.emptyList(), (List<?>) group, null));
            }
            List<?> additional = rows.attempt(CIRCUITS, "neicustomdiagram", -1, "additional_circuits", () -> {
                Field field = type.getDeclaredField("additionalDiagramItems");
                field.setAccessible(true);
                return (List<?>) field.get(instance);
            }, Collections.emptyList());
            if (!additional.isEmpty()) families.add(new CircuitFamily("items", Collections.emptyList(), additional, null));
            Method stack = Class.forName(PACKAGE + "api.diagram.component.ItemComponent").getMethod("stack", int.class);
            return new Circuits(families, stack);
        }

        void emit(int index, CaptureRows rows, boolean localeOnly) throws Exception {
            CircuitFamily family = families.get(index);
            if (family.steps().isEmpty()) throw new IllegalArgumentException("Circuit family has no steps");
            ItemStack representative = item(family.steps().get(0));
            String key = StackSerializer.item(representative).key();
            String id = family.kind() + ":" + key;
            String name = representative.copy().getDisplayName();
            if (name == null || name.isEmpty()) name = id;
            JsonArray tooltip = new JsonArray();
            if (localeOnly) {
                DomainRows.locale(rows, CIRCUITS, id, name, tooltip);
                return;
            }
            JsonArray links = new JsonArray();
            JsonArray boards = new JsonArray();
            JsonArray steps = new JsonArray();
            for (Object board : family.boards()) {
                String boardKey = StackSerializer.item(item(board)).key();
                links.add(new JsonPrimitive(boardKey));
                boards.add(new JsonPrimitive(boardKey));
            }
            StringBuilder search = new StringBuilder();
            for (int i = 0; i < family.steps().size(); i++) {
                ItemStack item = i == 0 ? representative : item(family.steps().get(i));
                String stepKey = i == 0 ? key : StackSerializer.item(item).key();
                String label = i == 0 ? name : item.copy().getDisplayName();
                Integer level = family.startTier() == null ? null : family.startTier() + i;
                String tier = level != null && level >= 0 && level < GTValues.VN.length ? GTValues.VN[level] : null;
                if (search.length() > 0) search.append(' ');
                search.append(label);
                if (tier != null) search.append(' ').append(tier);
                steps.add(object("item", stepKey, "tier", tier));
                links.add(new JsonPrimitive(stepKey));
            }
            DomainRows.emit(rows, domain(CIRCUITS, id, name, search.toString(), links,
                    object("kind", family.kind(), "order", index, "boards", boards, "steps", steps)), tooltip);
        }

        private ItemStack item(Object component) throws ReflectiveOperationException {
            return ((ItemStack) stack.invoke(component, 1)).copy();
        }

        private static Method accessible(Class<?> type, String name) throws NoSuchMethodException {
            Method method = type.getDeclaredMethod(name);
            method.setAccessible(true);
            return method;
        }
    }

    private static JsonObject domain(String domain, String id, String name, String search, JsonArray links,
                                     JsonObject data) {
        return object("domain", domain, "id", id, "name", name, "searchText", search, "linkedItems", links, "data", data);
    }

    static String colorHex(int red, int green, int blue) {
        return String.format(Locale.ROOT, "#%02X%02X%02X", clamp(red), clamp(green), clamp(blue));
    }

    private static int clamp(int channel) { return Math.max(0, Math.min(255, channel)); }
}
