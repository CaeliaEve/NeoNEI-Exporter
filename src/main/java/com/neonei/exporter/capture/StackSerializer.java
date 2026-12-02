package com.neonei.exporter.capture;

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

import static com.neonei.exporter.capture.CaptureRows.object;

final class StackSerializer {
    record ItemRef(String key, String registry, int meta, JsonElement nbt) {
        String iconKey() { return EntityKey.itemIconKey(key); }
    }

    record FluidRef(String key, String registry, JsonElement nbt) {
        String iconKey() { return EntityKey.fluidIconKey(key); }
    }

    static ItemRef item(ItemStack stack) {
        if (stack == null || stack.getItem() == null) throw new IllegalArgumentException("Empty item stack");
        String registry = GameData.getItemRegistry().getNameForObject(stack.getItem());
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
        String key = ref.key();
        int limit = rows.attempt("items", key, order, "stack_limit", stack::getMaxStackSize, 64);
        int durability = rows.attempt("items", key, order, "durability", stack::getMaxDamage, 0);
        JsonArray ores = rows.attempt("items", key, order, "ore_names", () -> {
            JsonArray names = new JsonArray();
            for (int id : OreDictionary.getOreIDs(stack)) names.add(new JsonPrimitive(OreDictionary.getOreName(id)));
            return names;
        }, new JsonArray());
        return object("key", key, "registry", ref.registry(), "meta", ref.meta(), "nbt", ref.nbt(),
                "modId", modId(ref.registry()), "neiOrder", order, "groupKey", groupKey, "stackLimit", limit,
                "durability", durability, "ores", ores, "iconKey", ref.iconKey());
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
