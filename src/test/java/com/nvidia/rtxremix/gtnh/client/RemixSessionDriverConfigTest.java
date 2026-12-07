package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemixSessionDriverConfigTest {
    @Test
    void createsDxvkConfWithLoweredDefaultDriverGate(@TempDir Path tempDir) throws Exception {
        RemixSession.ensureDxvkDriverOverride(tempDir, null);
        Path dxvkConf = tempDir.resolve("dxvk.conf");
        assertTrue(Files.isRegularFile(dxvkConf));
        String content = Files.readString(dxvkConf, StandardCharsets.UTF_8);
        assertTrue(content.contains("dxvk.nvidiaMinDriver = " + RemixSession.DEFAULT_MIN_NVIDIA_DRIVER));
    }

    @Test
    void preservesExistingUserDriverSettingUnlessExplicitPropertyProvided(@TempDir Path tempDir) throws Exception {
        Path dxvkConf = tempDir.resolve("dxvk.conf");
        Files.writeString(dxvkConf, "dxvk.nvidiaMinDriver = 560.70\n", StandardCharsets.UTF_8);

        RemixSession.ensureDxvkDriverOverride(tempDir, null);
        assertEquals("dxvk.nvidiaMinDriver = 560.70", Files.readString(dxvkConf, StandardCharsets.UTF_8).trim());

        RemixSession.ensureDxvkDriverOverride(tempDir, "525.00");
        assertEquals("dxvk.nvidiaMinDriver = 525.00", Files.readString(dxvkConf, StandardCharsets.UTF_8).trim());
    }

    @Test
    void appendsDriverSettingToExistingDxvkConfWithoutClobberingOtherOptions(@TempDir Path tempDir) throws Exception {
        Path dxvkConf = tempDir.resolve("dxvk.conf");
        Files.writeString(dxvkConf, "dxvk.enableAftermath = False\n", StandardCharsets.UTF_8);

        RemixSession.ensureDxvkDriverOverride(tempDir, null);
        String content = Files.readString(dxvkConf, StandardCharsets.UTF_8);
        assertTrue(content.contains("dxvk.enableAftermath = False"));
        assertTrue(content.contains("dxvk.nvidiaMinDriver = " + RemixSession.DEFAULT_MIN_NVIDIA_DRIVER));
    }

    @Test
    void skipsWritingOverrideWhenStrictOrDefaultRequested(@TempDir Path tempDir) {
        RemixSession.ensureDxvkDriverOverride(tempDir, "default");
        assertFalse(Files.exists(tempDir.resolve("dxvk.conf")));

        RemixSession.ensureDxvkDriverOverride(tempDir, "strict");
        assertFalse(Files.exists(tempDir.resolve("dxvk.conf")));
    }
}
