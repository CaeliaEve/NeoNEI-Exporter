package com.neonei.exporter.capture;

import codechicken.nei.ItemList;
import com.google.gson.JsonObject;
import com.neonei.exporter.job.ExportJob;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.resources.Language;
import net.minecraft.item.ItemStack;
import net.minecraft.server.integrated.IntegratedServer;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.neonei.exporter.capture.CaptureRows.object;
import static java.nio.charset.StandardCharsets.UTF_8;

final class GameEnvironment {
    static final String MC_VERSION = "1.7.10";
    static final String EXPORTER_VERSION = "0.1.0";

    record State(WorldClient world, boolean inWorld, String worldName, boolean neiLoaded, int itemCount,
                 String locale) {
        boolean ready() {
            return inWorld && neiLoaded;
        }

        JsonObject status(int handlerCount, ExportJob job) {
            return object("ready", ready(), "inWorld", inWorld, "worldName", worldName, "neiLoaded", neiLoaded,
                    "itemCount", itemCount, "locale", locale, "handlerCount", handlerCount, "mcVersion", MC_VERSION,
                    "exporterVersion", EXPORTER_VERSION, "job", job == null ? null : job.toJson());
        }
    }

    static State inspect() {
        Minecraft mc = Minecraft.getMinecraft();
        boolean inWorld = mc.theWorld != null && mc.thePlayer != null;
        IntegratedServer server = mc.getIntegratedServer();
        String worldName = !inWorld ? "" : server == null ? "multiplayer" : server.getWorldName();
        if (inWorld && server != null && (worldName == null || worldName.isEmpty())) worldName = server.getFolderName();
        List<ItemStack> items = ItemList.items;
        int count = items == null ? 0 : items.size();
        Language language = mc.getLanguageManager() == null ? null : mc.getLanguageManager().getCurrentLanguage();
        String locale = language == null ? "" : language.getLanguageCode();
        if (locale == null || !locale.matches("[a-zA-Z0-9_-]+")) locale = "en_US";
        return new State(mc.theWorld, inWorld, worldName == null ? "" : worldName,
                ItemList.loadFinished && count > 0, count, locale);
    }

    static JsonObject manifest(State state) {
        List<ModContainer> mods = Loader.instance().getModList();
        List<String> pairs = new ArrayList<>(mods.size());
        for (ModContainer mod : mods) pairs.add(mod.getModId() + "=" + mod.getVersion());
        Collections.sort(pairs);
        return object("mcVersion", MC_VERSION, "javaVersion", System.getProperty("java.version"),
                "modCount", mods.size(), "worldName", state.worldName(), "modsFingerprint", fingerprint(pairs));
    }

    static void requireWorld(WorldClient world) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld != world || mc.thePlayer == null) {
            throw new WorldChanged();
        }
    }

    static final class WorldChanged extends IllegalStateException {
        WorldChanged() { super("The client left or changed worlds during the export"); }
    }

    private static String fingerprint(List<String> pairs) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(String.join("\n", pairs).getBytes(UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte value : bytes) hex.append(Character.forDigit((value & 255) >>> 4, 16))
                    .append(Character.forDigit(value & 15, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
