package com.neonei.exporter;

import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.jar.JarFile;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class JarPackagingTest {
    @Test
    void distributableContainsOnlyJava8ClassesAndNoCoremod() throws Exception {
        String path = System.getProperty("neonei.reobfJar");
        assumeTrue(path != null, "Pass -Dneonei.reobfJar=<path> to inspect the distributable");
        try (JarFile jar = new JarFile(path)) {
            assertNotNull(jar.getJarEntry("mcmod.info"));
            assertNotNull(jar.getJarEntry("com/neonei/exporter/NeoNeiExporterMod.class"));
            assertTrue(jar.getManifest().getMainAttributes().keySet().stream().noneMatch(key ->
                    key.toString().toLowerCase(Locale.ROOT).startsWith("fmlcoreplugin")));
            for (var entry : jar.stream().toList()) {
                String name = entry.getName();
                assertFalse(name.startsWith("META-INF/versions/"), name);
                assertFalse(name.endsWith("module-info.class"), name);
                if (!name.endsWith(".class")) continue;
                try (var input = jar.getInputStream(entry)) {
                    byte[] bytes = input.readAllBytes();
                    int major = (bytes[6] & 0xff) << 8 | (bytes[7] & 0xff);
                    assertTrue(major <= 52, name + " has classfile version " + major);
                    String constants = new String(bytes, ISO_8859_1);
                    assertFalse(constants.contains("net/minecraft/launchwrapper/IClassTransformer"), name);
                    assertFalse(constants.contains("cpw/mods/fml/relauncher/IFMLLoadingPlugin"), name);
                }
            }
        }
    }
}
