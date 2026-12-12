package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.core.SceneCleanup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.LongSupplier;

/** Drives the Runtime's camera medium and the upstream underwater volumetric profile. */
final class UnderwaterLook implements AutoCloseable {
    private static final float PRIORITY = 20000f;
    private static final float BLEND_THRESHOLD = 0.5f;
    private final RemixAPI api;
    private final Path gameDirectory;
    private long layer;
    private boolean mediumSet;
    private boolean layerEnabled;
    private boolean failed;

    UnderwaterLook(RemixAPI api, Path gameDirectory) {
        this.api = api;
        this.gameDirectory = gameDirectory;
    }

    boolean available() { return !failed; }

    boolean active() { return !failed && mediumSet && layerEnabled; }

    /** Called only after a successful world composite, using this frame's coverage. */
    static boolean ownsOverlay(boolean active, int previewDepth, int terrainSections, boolean matchedTerrain,
            boolean complete, boolean partialVisible) {
        return active && previewDepth != 0 && terrainSections > 0 && matchedTerrain && (complete || partialVisible);
    }

    void update(boolean submerged, LongSupplier material) {
        if (!submerged) {
            clear();
            return;
        }
        if (failed || active()) return;
        try {
            if (layer == 0) layer = loadLayer();
            api.setCameraMediumMaterial(material.getAsLong());
            mediumSet = true;
            api.setConfigLayerBlending(layer, 1f, BLEND_THRESHOLD);
            layerEnabled = true;
        } catch (IOException | RuntimeException | LinkageError error) {
            failed = true;
            RemixClient.LOG.warn("Unable to enable the RTX underwater medium. Using host water effects.", error);
            clear();
        }
    }

    private long loadLayer() throws IOException {
        if (!api.isConfigLayersSupported()) throw new IllegalStateException("Runtime config layers unavailable");
        try (var packaged = UnderwaterLook.class.getResourceAsStream("/assets/rtxremixgtnh/config/water.conf")) {
            if (packaged == null) throw new IOException("Missing bundled water.conf");
            Path path = Files.createTempFile(gameDirectory.toAbsolutePath(), "rtx-gtnh-water-", ".conf");
            try {
                Files.copy(packaged, path, StandardCopyOption.REPLACE_EXISTING);
                // The Runtime parses the file synchronously and owns the layer until release.
                return api.acquireConfigLayer(path.toString(), PRIORITY, BLEND_THRESHOLD);
            } finally {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException error) {
                    RemixClient.LOG.debug("Unable to remove the temporary RTX water profile {}", path, error);
                }
            }
        }
    }

    void clear() {
        try {
            SceneCleanup.runAll(() -> {
                if (mediumSet) {
                    api.setCameraMediumMaterial(0);
                    mediumSet = false;
                }
            }, () -> {
                if (layerEnabled) {
                    api.setConfigLayerBlending(layer, 0f, BLEND_THRESHOLD);
                    layerEnabled = false;
                }
            });
        } catch (RuntimeException | LinkageError error) {
            if (!failed) RemixClient.LOG.warn("Unable to clear the RTX underwater profile.", error);
            failed = true;
        }
    }

    @Override public void close() {
        clear();
        if (layer != 0) {
            api.releaseConfigLayer(layer);
            layer = 0;
        }
    }
}
