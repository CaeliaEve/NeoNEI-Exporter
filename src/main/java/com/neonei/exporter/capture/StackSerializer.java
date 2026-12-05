package com.neonei.exporter.capture;

import codechicken.nei.item.ItemFluidDisplay;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.neonei.exporter.io.EntityKey;
import com.neonei.exporter.io.TypedNbt;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.oredict.OreDictionary;

import java.util.List;
import java.util.function.BiConsumer;

import static com.neonei.exporter.capture.CaptureRows.object;

final class StackSerializer {
    private static final ThreadLocal<BiConsumer<ItemRef, ItemStack>> OBSERVER = new ThreadLocal<>();

    record ItemRef(String key, String registry, int meta, JsonElement nbt) {
        String iconKey() { return EntityKey.itemIconKey(key); }
    }

    record FluidRef(String key, String registry, JsonElement nbt) {
        String iconKey() { return EntityKey.fluidIconKey(key); }
    }

    static ItemRef item(ItemStack stack) {
        ItemRef ref = itemIdentity(stack);
        var observer = OBSERVER.get();
        if (observer != null) {
            try {
                observer.accept(ref, stack);
            } catch (Throwable ignored) {
                // Discovery is best effort and must not affect serialization.
            }
        }
        return ref;
    }

    /** Observer stacks are borrowed and must be copied before calling mod code or retaining them. */
    static AutoCloseable observe(BiConsumer<ItemRef, ItemStack> observer) {
        var previous = OBSERVER.get();
        setObserver(observer);
        return () -> setObserver(previous);
    }

    private static void setObserver(BiConsumer<ItemRef, ItemStack> observer) {
        if (observer == null) OBSERVER.remove();
        else OBSERVER.set(observer);
    }

    /** Returns no item identity for virtual displays. Recipe projection reads their fluid separately. */
    static ItemRef catalogItemIdentity(ItemStack stack) {
        return itemIdentity(stack, true);
    }

    static ItemRef itemIdentity(ItemStack stack) {
        return itemIdentity(stack, false);
    }

    static boolean isNeiFluidDisplay(ItemStack stack, String registry) {
        return "NotEnoughItems:neiFluidDisplay".equals(registry)
                || (stack != null && stack.getItem() instanceof ItemFluidDisplay);
    }

    private static ItemRef itemIdentity(ItemStack stack, boolean catalogOnly) {
        if (stack == null || stack.getItem() == null) throw new IllegalArgumentException("Empty item stack");
        String registry = GameData.getItemRegistry().getNameForObject(stack.getItem());
        if (catalogOnly && isNeiFluidDisplay(stack, registry)) return null;
        if (registry == null || registry.isEmpty()) {
            throw new IllegalArgumentException("Unregistered item: " + stack.getItem().getClass().getName());
        }
        // ItemStack.getItemDamage() delegates to the item's potentially overridden getDamage.
        int meta = Items.feather.getDamage(stack);
        JsonElement nbt = TypedNbt.encode(stack.getTagCompound());
        return new ItemRef(EntityKey.itemKey(registry, meta, TypedNbt.canonicalEncodedBytes(nbt)), registry, meta, nbt);
    }

    static FluidRef fluid(FluidStack stack) {
        if (stack == null || stack.getFluid() == null) throw new IllegalArgumentException("Empty fluid stack");
        String registry = stack.getFluid().getName();
        JsonElement nbt = TypedNbt.encode(stack.tag);
        return new FluidRef(EntityKey.fluidKey(registry, TypedNbt.canonicalEncodedBytes(nbt)), registry, nbt);
    }

    static JsonObject itemRow(ItemRef ref, ItemStack stack, int order, String groupKey, CaptureRows rows)
            throws Exception {
        return itemRow(ref, stack, order, groupKey, false, rows);
    }

    static JsonObject hiddenItemRow(ItemRef ref, ItemStack stack, int order, CaptureRows rows) throws Exception {
        return itemRow(ref, stack, order, null, true, rows);
    }

    private static JsonObject itemRow(ItemRef ref, ItemStack stack, int order, String groupKey, boolean hidden,
                                      CaptureRows rows) throws Exception {
        String key = ref.key();
        int limit = rows.attempt("items", key, order, "stack_limit", stack::getMaxStackSize, 64);
        int durability = rows.attempt("items", key, order, "durability", stack::getMaxDamage, 0);
        boolean hasEffect = rows.attempt("items", key, order, "has_effect", () -> stack.copy().hasEffect(0), false);
        JsonArray ores = hidden ? new JsonArray() : rows.attempt("items", key, order, "ore_names", () -> {
            JsonArray names = new JsonArray();
            for (int id : OreDictionary.getOreIDs(stack)) names.add(new JsonPrimitive(OreDictionary.getOreName(id)));
            return names;
        }, new JsonArray());
        JsonObject row = object("key", key, "registry", ref.registry(), "meta", ref.meta(), "nbt", ref.nbt(),
                "modId", modId(ref.registry()), "neiOrder", order, "groupKey", groupKey, "stackLimit", limit,
                "durability", durability, "ores", ores, "iconKey", ref.iconKey());
        if (hasEffect) row.addProperty("hasEffect", true);
        if (hidden) row.addProperty("hidden", true);
        return row;
    }

    static JsonObject fluidRow(FluidRef ref, Fluid fluid) {
        String registeredOwner = FluidRegistry.getDefaultFluidName(fluid);
        return object("key", ref.key(), "registry", ref.registry(), "nbt", ref.nbt(),
                "modId", modId(registeredOwner == null ? ref.registry() : registeredOwner),
                "temperature", fluid.getTemperature(), "isGas", fluid.isGaseous(), "viscosity", fluid.getViscosity(),
                "luminosity", fluid.getLuminosity(), "density", fluid.getDensity(), "iconKey", ref.iconKey());
    }

    static void itemLocale(ItemRef ref, ItemStack stack, int index, CaptureRows rows) throws Exception {
        ItemStack safe = rows.attempt("locales", ref.key(), index, "copy_stack", stack::copy, null);
        if (safe == null) return;
        String name = rows.attempt("locales", ref.key(), index, "item_name", safe::getDisplayName, ref.registry());
        JsonArray tooltip = rows.attempt("locales", ref.key(), index, "item_tooltip",
                () -> strings(safe.getTooltip(Minecraft.getMinecraft().thePlayer, false)), new JsonArray());
        rows.locale("item", ref.key(), name == null ? ref.registry() : name, tooltip);
    }

    static void fluidLocale(FluidRef ref, FluidStack stack, int index, CaptureRows rows) throws Exception {
        String name = rows.attempt("locales", ref.key(), index, "fluid_name",
                () -> stack.getFluid().getLocalizedName(stack), ref.registry());
        rows.locale("fluid", ref.key(), name == null ? ref.registry() : name, new JsonArray());
    }

    private static JsonArray strings(List<String> values) {
        JsonArray array = new JsonArray();
        if (values != null) for (String value : values) if (value != null) array.add(new JsonPrimitive(value));
        return array;
    }

    private static String modId(String registry) {
        int separator = registry == null ? -1 : registry.indexOf(':');
        return separator > 0 ? registry.substring(0, separator) : "unknown";
    }
}
