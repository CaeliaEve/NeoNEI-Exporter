package com.neonei.exporter.job;

import java.util.Locale;

public enum ExportMode {
    DATA, ICONS, LOCALE, ALL;

    public String jsonName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static ExportMode parse(String name) {
        for (ExportMode mode : values()) {
            if (mode.jsonName().equals(name)) return mode;
        }
        throw new IllegalArgumentException("mode must be data, icons, locale, or all");
    }
}
