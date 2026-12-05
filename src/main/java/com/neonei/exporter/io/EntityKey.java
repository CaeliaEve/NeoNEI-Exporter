package com.neonei.exporter.io;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class EntityKey {
    private EntityKey() {}

    public static String itemKey(String registry, int meta, byte[] canonicalNbtBytes) {
        return Objects.requireNonNull(registry, "registry") + "@" + meta + suffix(canonicalNbtBytes);
    }

    public static String fluidKey(String registry, byte[] canonicalNbtBytes) {
        return "fluid:" + Objects.requireNonNull(registry, "registry") + suffix(canonicalNbtBytes);
    }

    public static String itemIconKey(String itemKey) {
        return "i_" + hash16(itemKey.getBytes(UTF_8));
    }

    public static String fluidIconKey(String fluidKey) {
        return "f_" + hash16(fluidKey.getBytes(UTF_8));
    }

    public static String blockTextureKey(byte[] png) {
        return "b_" + hash16(png);
    }

    private static String suffix(byte[] nbt) {
        return nbt == null || nbt.length == 0 ? "" : "#" + hash16(nbt);
    }

    private static String hash16(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(Character.forDigit((digest[i] & 0xf0) >>> 4, 16));
                hex.append(Character.forDigit(digest[i] & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
