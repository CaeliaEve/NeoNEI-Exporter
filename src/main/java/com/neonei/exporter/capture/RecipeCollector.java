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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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

    void collectIconTargets(CaptureSession session, ItemFluidCollector.CapturedCatalog catalog) throws Exception {
        Set<String> seen = new HashSet<>();
        for (var target : catalog.items()) seen.add(target.iconKey());
        List<ICraftingHandler> handlers = session.game(rows -> registered());
        session.batches("category_icons", handlers.size(), 64, (index, rows) -> {
            ICraftingHandler handler = handlers.get(index);
            String id = handler == null ? "NEI" : handler.getClass().getName();
            var stacks = rows.attempt("categories", id, index, "catalysts",
                    () -> RecipeCatalysts.getRecipeCatalysts(handler), null);
            var target = categoryIcon(handler, stacks, id, index, rows);
            if (target == null || seen.contains(target.iconKey())) return;
            ItemStack copy = rows.attempt("icons", target.iconKey(), index, "copy_stack", target.value()::copy, null);
            if (copy != null) {
                copy.stackSize = 1;
                ItemStack fallback = target.fallback() == null ? null : rows.attempt(
                        "icons", target.iconKey(), index, "copy_catalyst", target.fallback()::copy, null);
                if (fallback != null) fallback.stackSize = 1;
                catalog.items().add(new ItemFluidCollector.IconTarget<>(target.iconKey(), copy, fallback));
                seen.add(target.iconKey());
            }
        });
    }

    private static ItemFluidCollector.IconTarget<ItemStack> categoryIcon(ICraftingHandler handler,
            List<PositionedStack> catalysts, String id, int index, CaptureRows rows) throws Exception {
        var tab = rows.attempt("categories", id, index, "category_icon", () -> {
            var info = GuiRecipeTab.getHandlerInfo(handler);
            ItemStack stack = info == null ? null : info.getItemStack();
            if (stack == null) return null;
            ItemStack copy = stack.copy();
            return new ItemFluidCollector.IconTarget<>(StackSerializer.item(copy).iconKey(), copy);
        }, null);
        if (catalysts != null) for (PositionedStack catalyst : catalysts) {
            if (catalyst == null) continue;
            var target = rows.attempt("categories", id, index, "catalyst_identity", () -> {
                ItemStack copy = catalyst.item.copy();
                return new ItemFluidCollector.IconTarget<>(StackSerializer.item(copy).iconKey(), copy);
            }, null);
            if (target != null) return tab == null ? target
                    : new ItemFluidCollector.IconTarget<>(tab.iconKey(), tab.value(), target.value());
        }
        return tab;
    }

    private static Handler describe(ICraftingHandler handler, int index, CaptureRows.FailureSink diagnose)
            throws Exception {
        RecipeAdapter adapter = VANILLA.supports(handler) ? VANILLA : optionalAdapter(handler);
        if (Loader.isModLoaded("Thaumcraft") && TcRecipeAdapter.INSTANCE.supports(handler)) {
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
        List<PositionedStack> stacks = rows.attempt("categories", id, index, "catalysts",
                () -> RecipeCatalysts.getRecipeCatalysts(handler.instance()), null);
        if (stacks != null) for (PositionedStack stack : stacks) {
            if (stack == null) continue;
            var ref = rows.attempt("categories", id, index, "catalyst_identity",
                    () -> StackSerializer.item(stack.item.copy()), null);
            if (ref != null) {
                catalysts.add(new JsonPrimitive(ref.key()));
            }
        }
        var icon = categoryIcon(handler.instance(), stacks, id, index, rows);
        return object("id", id, "order", index, "handler", handler.className(), "adapter", handler.adapter().name(),
                "iconKey", icon == null ? "" : icon.iconKey(), "catalysts", catalysts);
    }
}
