package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.GuiCraftingRecipe;
import codechicken.nei.recipe.GuiRecipeTab;
import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.RecipeCatalysts;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import cpw.mods.fml.common.FMLLog;
import cpw.mods.fml.common.Loader;
import net.minecraft.item.ItemStack;
import net.minecraft.util.StatCollector;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static com.neonei.exporter.capture.CaptureRows.object;
import static com.neonei.exporter.io.DumpWriter.Section.CATEGORIES;

final class RecipeCollector {
    private static final RecipeAdapter VANILLA = new VanillaCraftingAdapter();
    private static final RecipeAdapter GENERIC = new GenericNeiAdapter();

    private record Handler(ICraftingHandler instance, RecipeAdapter adapter, String id, String className,
                           String name, int index) {
        JsonObject inspect() {
            return object("id", id, "className", className, "matchedAdapter", adapter.name(), "name", name);
        }
    }

    private record CategoryStack(StackSerializer.ItemRef ref, ItemStack stack) {}

    @FunctionalInterface
    private interface CategoryStacks {
        void accept(List<CategoryStack> catalysts, CategoryStack tab, int index, CaptureRows rows) throws Exception;
    }

    JsonArray inspect() throws Exception {
        JsonArray result = new JsonArray();
        List<ICraftingHandler> registered = registered();
        for (int index = 0; index < registered.size(); index++) {
            int order = index;
            CaptureRows.FailureSink log = failure -> FMLLog.warning("NeoNEI Exporter could not inspect handler %s: %s",
                    order, CaptureRows.describe(failure));
            Handler handler = CaptureRows.isolate(() -> describe(registered.get(order), order, log), log, null);
            if (handler != null) result.add(handler.inspect());
        }
        return result;
    }

    static int handlerCount() {
        return registered().size();
    }

    private static List<ICraftingHandler> registered() {
        List<ICraftingHandler> result = new ArrayList<>();
        append(result, GuiCraftingRecipe.craftinghandlers);
        append(result, GuiCraftingRecipe.serialCraftingHandlers);
        return result;
    }

    private static void append(List<ICraftingHandler> result, List<ICraftingHandler> handlers) {
        synchronized (handlers) {
            result.addAll(handlers);
        }
    }

    void collect(CaptureSession session, boolean localeOnly) throws Exception {
        List<ICraftingHandler> registered = session.game(rows -> registered());
        List<Handler> selected = new ArrayList<>();
        List<String> filters = session.ctx.handlers();
        session.batches("categories", registered.size(), 64, (index, rows) -> {
            ICraftingHandler instance = registered.get(index);
            String className = instance == null ? "NEI" : instance.getClass().getName();
            Handler handler = rows.attempt("categories", className, index, "handler_metadata",
                    () -> describe(instance, index, failure -> rows.warn("categories", className, index,
                            "category_name", CaptureRows.describe(failure))), null);
            if (handler == null || (!filters.isEmpty()
                    && !filters.contains(handler.id()) && !filters.contains(className))) return;
            rows.locale("category", handler.id(), handler.name(), new JsonArray());
            if (!localeOnly) {
                rows.row(CATEGORIES, category(handler, rows));
                selected.add(handler);
            }
        });
        for (Handler handler : selected) {
            session.ctx.checkCancelled();
            RecipeEmitContext emit = new RecipeEmitContext(session, handler.id(), handler.adapter().name());
            AdapterIsolation.run(() -> {
                handler.adapter().collect(handler.instance(), emit);
                return null;
            }, failure -> {
                CaptureRows rows = session.newRows();
                rows.warn("recipes", handler.id(), handler.index(), "adapter_failure", CaptureRows.describe(failure));
                rows.flush(session.writer);
            });
        }
    }

    static final class AdapterIsolation {
        static void run(Callable<Void> adapter, CaptureRows.FailureSink diagnose) throws Exception {
            CaptureRows.isolate(adapter, failure -> {
                // Disk and world failures belong to the export, not to the current adapter.
                if (failure instanceof IOException io) throw io;
                if (failure instanceof GameEnvironment.WorldChanged world) throw world;
                diagnose.accept(failure);
            }, null);
        }
    }

    private static void collectCategoryStacks(CaptureSession session, String stage, CategoryStacks collect)
            throws Exception {
        List<ICraftingHandler> handlers = session.game(rows -> registered());
        session.batches(stage, handlers.size(), 256, (index, rows) -> {
            ICraftingHandler handler = handlers.get(index);
            if (handler == null) return;
            String id = handler.getClass().getName();
            collect.accept(catalysts(handler, id, index, rows), tab(handler, id, index, rows), index, rows);
        });
    }

    void collectHiddenCatalysts(CaptureSession session, HiddenItemCollector hidden) throws Exception {
        collectCategoryStacks(session, "hidden_catalysts", (catalysts, tab, index, rows) -> {
            for (var catalyst : catalysts) hidden.recordExact(catalyst.ref(), catalyst.stack());
            if (tab != null) hidden.recordExact(tab.ref(), tab.stack());
        });
    }

    void collectIconTargets(CaptureSession session, ItemFluidCollector.CapturedCatalog catalog) throws Exception {
        Map<String, Integer> positions = new HashMap<>();
        for (int i = 0; i < catalog.items().size(); i++) positions.putIfAbsent(catalog.items().get(i).iconKey(), i);
        collectCategoryStacks(session, "category_icons", (catalysts, tab, index, rows) -> {
            for (var catalyst : catalysts) queueIcon(catalog, positions, catalyst, null, index, rows);
            if (tab != null) queueIcon(catalog, positions, tab,
                    catalysts.isEmpty() ? null : catalysts.get(0), index, rows);
        });
    }

    private static void queueIcon(ItemFluidCollector.CapturedCatalog catalog, Map<String, Integer> positions,
                                  CategoryStack primary, CategoryStack catalyst, int index, CaptureRows rows)
            throws Exception {
        String key = primary.ref().iconKey();
        Integer position = positions.get(key);
        boolean needsFallback = catalyst != null && !key.equals(catalyst.ref().iconKey());
        if (position != null) {
            var target = catalog.items().get(position);
            // A hidden tab may already have been queued when the catalog rows were emitted.
            if (needsFallback && target.fallback() == null && !catalog.indexedKeys().contains(primary.ref().key())) {
                ItemStack fallback = iconCopy(catalyst.stack(), key, index, "copy_catalyst", rows);
                if (fallback != null) catalog.items().set(position, new ItemFluidCollector.IconTarget<>(
                        key, target.value(), fallback, target.catalogKey()));
            }
            return;
        }
        ItemStack copy = iconCopy(primary.stack(), key, index, "copy_stack", rows);
        if (copy == null) return;
        ItemStack fallback = needsFallback ? iconCopy(catalyst.stack(), key, index, "copy_catalyst", rows) : null;
        positions.put(key, catalog.items().size());
        catalog.items().add(new ItemFluidCollector.IconTarget<>(key, copy, fallback, primary.ref().key()));
    }

    private static ItemStack iconCopy(ItemStack stack, String key, int index, String code, CaptureRows rows)
            throws Exception {
        return rows.attempt("icons", key, index, code, () -> {
            ItemStack copy = stack.copy();
            copy.stackSize = 1;
            return copy;
        }, null);
    }

    private static CategoryStack tab(ICraftingHandler handler, String id, int index, CaptureRows rows) throws Exception {
        return rows.attempt("categories", id, index, "category_icon", () -> {
            var info = GuiRecipeTab.getHandlerInfo(handler);
            ItemStack stack = info == null ? null : info.getItemStack();
            if (stack == null) return null;
            var ref = StackSerializer.catalogItemIdentity(stack);
            return ref == null ? null : new CategoryStack(ref, stack);
        }, null);
    }

    private static List<CategoryStack> catalysts(ICraftingHandler handler, String id, int index, CaptureRows rows)
            throws Exception {
        List<PositionedStack> stacks = rows.attempt("categories", id, index, "catalysts",
                () -> RecipeCatalysts.getRecipeCatalysts(handler), null);
        if (stacks == null || stacks.isEmpty()) return List.of();
        List<CategoryStack> result = new ArrayList<>(stacks.size());
        for (PositionedStack catalyst : stacks) {
            ItemStack stack = catalyst == null ? null : catalyst.item;
            if (stack == null) continue;
            var ref = rows.attempt("categories", id, index, "catalyst_identity",
                    () -> StackSerializer.catalogItemIdentity(stack), null);
            if (ref != null) result.add(new CategoryStack(ref, stack));
        }
        return result;
    }

    private static Handler describe(ICraftingHandler handler, int index, CaptureRows.FailureSink diagnose)
            throws Exception {
        RecipeAdapter adapter = VANILLA.supports(handler) ? VANILLA : optionalAdapter(handler);
        if (Loader.isModLoaded("Thaumcraft") && TcRecipeAdapter.INSTANCE.supports(handler)
                && TcRecipeAdapter.available(handler.getClass().getName())) {
            adapter = TcRecipeAdapter.INSTANCE;
        }
        if (Loader.isModLoaded("gregtech")) {
            if (GtRecipeAdapter.INSTANCE.supports(handler)) adapter = GtRecipeAdapter.INSTANCE;
            else if (GtSpaceExtractionRecipeAdapter.INSTANCE.supports(handler))
                adapter = GtSpaceExtractionRecipeAdapter.INSTANCE;
        }
        String id = adapter.categoryId(handler);
        boolean gt = "gt5u".equals(adapter.name());
        String name = CaptureRows.isolate(() -> gt && StatCollector.canTranslate(id)
                ? StatCollector.translateToLocal(id) : handler.getRecipeName(), diagnose, id);
        return new Handler(handler, adapter, id, handler.getClass().getName(),
                name == null || name.isEmpty() ? id : name, index);
    }

    private static RecipeAdapter optionalAdapter(ICraftingHandler handler) {
        if (Loader.isModLoaded("Forestry") && ForestryRecipeAdapter.INSTANCE.supports(handler))
            return ForestryRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("EnderIO") && EnderIoRecipeAdapter.INSTANCE.supports(handler))
            return EnderIoRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("Botania") && BotaniaRecipeAdapter.INSTANCE.supports(handler))
            return BotaniaRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("TConstruct") && TConstructRecipeAdapter.INSTANCE.supports(handler))
            return TConstructRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("Avaritia") && AvaritiaRecipeAdapter.INSTANCE.supports(handler))
            return AvaritiaRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("AWWayofTime") && BloodMagicRecipeAdapter.INSTANCE.supports(handler))
            return BloodMagicRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("Railcraft") && RailcraftRecipeAdapter.INSTANCE.supports(handler))
            return RailcraftRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("BuildCraft|Core") && BuildCraftRecipeAdapter.INSTANCE.supports(handler))
            return BuildCraftRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("appliedenergistics2") && Ae2RecipeAdapter.INSTANCE.supports(handler))
            return Ae2RecipeAdapter.INSTANCE;
        if ((Loader.isModLoaded("BinnieCore") || Loader.isModLoaded("Genetics") || Loader.isModLoaded("ExtraTrees"))
                && BinnieRecipeAdapter.INSTANCE.supports(handler))
            return BinnieRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("IC2") && Ic2RecipeAdapter.INSTANCE.supports(handler))
            return Ic2RecipeAdapter.INSTANCE;
        if ((Loader.isModLoaded("witchery") || Loader.isModLoaded("WitcheryExtras"))
                && WitcheryRecipeAdapter.INSTANCE.supports(handler))
            return WitcheryRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("ExtraUtilities") && ExtraRecipeAdapter.EXTRA_UTILS.supports(handler))
            return ExtraRecipeAdapter.EXTRA_UTILS;
        if (Loader.isModLoaded("GalacticraftAmunRa") && ExtraRecipeAdapter.AMUN_RA.supports(handler))
            return ExtraRecipeAdapter.AMUN_RA;
        if (Loader.isModLoaded("enhancedlootbags") && LootBagRecipeAdapter.INSTANCE.supports(handler))
            return LootBagRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("gendustry") && GendustryRecipeAdapter.INSTANCE.supports(handler))
            return GendustryRecipeAdapter.INSTANCE;
        if (Loader.isModLoaded("vendingmachine") && VendingMachineRecipeAdapter.INSTANCE.supports(handler))
            return VendingMachineRecipeAdapter.INSTANCE;
        return GENERIC;
    }

    private static JsonObject category(Handler handler, CaptureRows rows) throws Exception {
        String id = handler.id();
        int index = handler.index();
        JsonArray catalysts = new JsonArray();
        var stacks = catalysts(handler.instance(), id, index, rows);
        for (var catalyst : stacks) catalysts.add(new JsonPrimitive(catalyst.ref().key()));
        var icon = tab(handler.instance(), id, index, rows);
        if (icon == null && !stacks.isEmpty()) icon = stacks.get(0);
        return object("id", id, "order", index, "handler", handler.className(), "adapter", handler.adapter().name(),
                "iconKey", icon == null ? "" : icon.ref().iconKey(), "catalysts", catalysts);
    }
}
