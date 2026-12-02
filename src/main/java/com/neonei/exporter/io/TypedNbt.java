package com.neonei.exporter.io;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import cpw.mods.fml.relauncher.ReflectionHelper;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByte;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagFloat;
import net.minecraft.nbt.NBTTagInt;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLong;
import net.minecraft.nbt.NBTTagShort;
import net.minecraft.nbt.NBTTagString;

import java.lang.reflect.Field;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Encodes the values and types of the NBT tags supported by Minecraft 1.7.10. */
public final class TypedNbt {
    private static final int MAX_DEPTH = 48;
    private static final int MAX_NODES = 65_536;
    private static final int MAX_PAYLOAD = 512 * 1024;
    private static final String[] TYPES = {
            "end", "byte", "short", "int", "long", "float", "double", "byte_array", "string",
            "list", "compound", "int_array"
    };
    private int nodes;
    private int payload;

    private TypedNbt() {}

    public static JsonElement encode(NBTBase tag) {
        return tag == null ? JsonNull.INSTANCE : new TypedNbt().encodeNode(tag, 0);
    }

    /** Returns empty bytes for absent NBT; an empty compound has its own canonical encoding. */
    public static byte[] canonicalBytes(NBTBase tag) {
        return canonicalEncodedBytes(encode(tag));
    }

    /** Canonicalize a value already produced by {@link #encode}. */
    public static byte[] canonicalEncodedBytes(JsonElement encoded) {
        if (encoded.isJsonNull()) return new byte[0];
        byte[] bytes = JsonText.canonical(encoded).getBytes(UTF_8);
        if (bytes.length > MAX_PAYLOAD) throw new IllegalArgumentException("Canonical NBT exceeds 512 KiB");
        return bytes;
    }

    private JsonObject encodeNode(NBTBase tag, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("NBT nesting exceeds " + MAX_DEPTH);
        addNodes(1);
        int type = tag.getId();
        if (type < 1 || type >= TYPES.length) throw new IllegalArgumentException("Unsupported NBT type " + type);
        JsonObject json = new JsonObject();
        json.addProperty("type", TYPES[type]);
        switch (type) {
            case 1 -> json.addProperty("value", Byte.toString(((NBTTagByte) tag).func_150290_f()));
            case 2 -> json.addProperty("value", Short.toString(((NBTTagShort) tag).func_150289_e()));
            case 3 -> json.addProperty("value", Integer.toString(((NBTTagInt) tag).func_150287_d()));
            case 4 -> json.addProperty("value", Long.toString(((NBTTagLong) tag).func_150291_c()));
            case 5 -> json.addProperty("value", String.format(Locale.ROOT, "%08x",
                    Float.floatToRawIntBits(((NBTTagFloat) tag).func_150288_h())));
            case 6 -> json.addProperty("value", String.format(Locale.ROOT, "%016x",
                    Double.doubleToRawLongBits(((NBTTagDouble) tag).func_150286_g())));
            case 7 -> {
                byte[] bytes = ((NBTTagByteArray) tag).func_150292_c();
                addPayload(bytes.length);
                json.addProperty("value", Base64.getEncoder().encodeToString(bytes));
            }
            case 8 -> {
                String text = ((NBTTagString) tag).func_150285_a_();
                addPayload(text.length());
                json.addProperty("value", text);
            }
            case 9 -> encodeList((NBTTagList) tag, depth, json);
            case 10 -> {
                NBTTagCompound compound = (NBTTagCompound) tag;
                JsonObject values = new JsonObject();
                for (Object key : compound.func_150296_c()) {
                    String name = (String) key;
                    addPayload(name.length());
                    values.add(name, encodeNode(compound.getTag(name), depth + 1));
                }
                json.add("value", values);
            }
            case 11 -> {
                int[] ints = ((NBTTagIntArray) tag).func_150302_c();
                addNodes(ints.length);
                JsonArray values = new JsonArray();
                for (int value : ints) values.add(new JsonPrimitive(Integer.toString(value)));
                json.add("value", values);
            }
            default -> throw new AssertionError(type);
        }
        return json;
    }

    private void encodeList(NBTTagList original, int depth, JsonObject json) {
        int elementType = original.func_150303_d();
        if (elementType < 0 || elementType >= TYPES.length) {
            throw new IllegalArgumentException("Unsupported NBT list element type " + elementType);
        }
        if (original.tagCount() > MAX_NODES - nodes) throw new IllegalArgumentException("NBT exceeds node limit");
        json.addProperty("element", TYPES[elementType]);

        // The 1.7.10 API has no generic indexed getter. Remove from a shallow copy's tail in linear
        // time. The vanilla deep copy could recurse past the depth limit before we can check it.
        NBTTagList copy = ListAccess.shallowCopy(original);
        JsonElement[] entries = new JsonElement[copy.tagCount()];
        for (int i = entries.length - 1; i >= 0; i--) entries[i] = encodeNode(copy.removeTag(i), depth + 1);
        JsonArray values = new JsonArray();
        for (JsonElement entry : entries) values.add(entry);
        json.add("value", values);
    }

    private void addNodes(int count) {
        if (count > MAX_NODES - nodes) throw new IllegalArgumentException("NBT exceeds node limit");
        nodes += count;
    }

    private void addPayload(int count) {
        if (count > MAX_PAYLOAD - payload) throw new IllegalArgumentException("NBT payload exceeds size limit");
        payload += count;
    }

    private static final class ListAccess {
        private static final Field TAGS = ReflectionHelper.findField(NBTTagList.class, "tagList", "field_74747_a");

        private static NBTTagList shallowCopy(NBTTagList original) {
            NBTTagList copy = new NBTTagList();
            try {
                for (Object element : (List<?>) TAGS.get(original)) copy.appendTag((NBTBase) element);
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException("Cannot read NBT list entries", failure);
            }
            return copy;
        }
    }
}
