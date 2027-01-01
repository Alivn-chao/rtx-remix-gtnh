package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.core.ZoneDefinition;
import com.nvidia.rtxremix.core.ZoneRegistry;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Port of NVIDIA upstream {@code ConfLayerDriver}: drives native C API 0.19.0 config
 * option-layers for time-of-day (dawn/day/dusk/night), weather (rain/thunder),
 * underwater volumetrics, volumetric settling, view-distance fade, underground caves,
 * discovered biome/dimension profiles, and player-defined spatial atmosphere zones
 * across both mod-global and per-world conf roots with hot-reload support.
 */
final class UpstreamProfileDriver implements AutoCloseable {
    interface Backend {
        long acquire(String path, float priority, float blendThreshold);
        void blend(long handle, float strength, float blendThreshold);
        void release(long handle);

        static Backend of(RemixAPI api) {
            return new Backend() {
                @Override public long acquire(String path, float priority, float blendThreshold) {
                    return api.acquireConfigLayer(path, priority, blendThreshold);
                }
                @Override public void blend(long handle, float strength, float blendThreshold) {
                    api.setConfigLayerBlending(handle, strength, blendThreshold);
                }
                @Override public void release(long handle) {
                    api.releaseConfigLayer(handle);
                }
            };
        }
    }

    record TimeStrengths(float dawn, float day, float dusk, float night) {
        static final TimeStrengths ZERO = new TimeStrengths(0f, 0f, 0f, 0f);
    }

    static final long DAY_LENGTH_TICKS = 24000L;
    static final long DAWN_TO_DAY_END_TICK = 1000L;
    static final long DAY_TO_DUSK_START_TICK = 11000L;
    static final long DUSK_TICK = 12000L;
    static final long DUSK_TO_NIGHT_END_TICK = 13000L;
    static final long NIGHT_TO_DAWN_START_TICK = 23000L;
    static final float SMOOTHING_FACTOR = 2.0f;
    static final float SNAP_EPSILON = 0.001f;
    static final float SEND_EPSILON = 1.0e-4f;
    private static final float MAX_FRAME_DT = 0.25f;
    private static final float SETTLING_HOLD_SECONDS = 0.75f;
    private static final Pattern ACTIVE_KEY_PATTERN = Pattern.compile("^\\s*[A-Za-z0-9._]+\\s*=.*");
    private static final String RESOURCE_ROOT = "/assets/rtxremixgtnh/confs/";
    private static final List<String> BUNDLED_CONFS = List.of(
            "water.conf",
            "view_distance.conf",
            "volumetrics/settling.conf",
            "weather/rain.conf",
            "weather/thunder.conf",
            "time/dawn.conf",
            "time/day.conf",
            "time/dusk.conf",
            "time/night.conf",
            "zones/cave.conf",
            "zones/reactor.conf",
            "zones/warm_hall.conf",
            "biomes/plains.conf",
            "biomes/desert.conf",
            "biomes/snow.conf",
            "biomes/swamp.conf",
            "biomes/jungle.conf",
            "biomes/taiga.conf",
            "biomes/mesa.conf",
            "dimensions/nether.conf",
            "dimensions/the_end.conf",
            "dimensions/space.conf",
            "dimensions/space_atmosphere.conf",
            "dimensions/twilight_forest.conf");

    private static final class LiveLayer {
        final String key;
        final String channel;
        final Path file;
        final float priority;
        final float threshold;
        final boolean smoothed;
        final boolean inert;
        long handle;
        float current;
        float lastSent = Float.NaN;

        LiveLayer(String key, String channel, Path file, float priority, float threshold,
                boolean smoothed, boolean inert) {
            this.key = key;
            this.channel = channel;
            this.file = file;
            this.priority = priority;
            this.threshold = threshold;
            this.smoothed = smoothed;
            this.inert = inert;
        }
    }

    private final Backend backend;
    private final Path modConfRoot;
    private final Path globalZonesFile;
    private final ZoneRegistry zoneRegistry = new ZoneRegistry();
    private final Map<String, LiveLayer> layers = new LinkedHashMap<>();
    private final List<LiveLayer> biomeLayers = new ArrayList<>();
    private final List<LiveLayer> zoneLayers = new ArrayList<>();
    private final List<LiveLayer> dimensionLayers = new ArrayList<>();
    private Path worldConfRoot;
    private Path activeZonesFile;
    private boolean zonesLoaded;
    private boolean acquired;
    private boolean failed;
    private long lastUpdateNanos;
    private float settlingHoldRemaining;
    private float lastRainTarget;
    private float lastThunderTarget;

    UpstreamProfileDriver(RemixAPI api, Path gameDirectory) {
        this(api.isConfigLayersSupported() ? Backend.of(api) : null,
                gameDirectory.resolve("rtx-remix/mods/minecraft-logic/confs"));
    }

    UpstreamProfileDriver(Backend backend, Path modConfRoot) {
        this.backend = backend;
        this.modConfRoot = modConfRoot;
        this.globalZonesFile = modConfRoot.getParent() != null
                ? modConfRoot.getParent().resolve("zones.cfg") : modConfRoot.resolve("zones.cfg");
        this.activeZonesFile = globalZonesFile;
        if (backend == null) this.failed = true;
    }

    boolean active() {
        return acquired && !failed;
    }

    ZoneRegistry zoneRegistry() {
        return zoneRegistry;
    }

    /**
     * Switches world-scoped profile root ({@code <worldDir>/rtx-remix/confs}) and zone
     * persistence file. Passing {@code null} falls back to global mod-root zones.
     */
    void setWorldRoot(Path worldDirectory) {
        Path nextWorldConf = worldDirectory == null ? null : worldDirectory.resolve("rtx-remix/confs");
        Path nextZonesFile = worldDirectory == null ? globalZonesFile : worldDirectory.resolve("rtx-remix/zones.cfg");
        boolean rootChanged = (worldConfRoot == null ? nextWorldConf != null : !worldConfRoot.equals(nextWorldConf));
        boolean zonesChanged = !nextZonesFile.equals(activeZonesFile);
        if (!rootChanged && !zonesChanged && zonesLoaded) return;
        worldConfRoot = nextWorldConf;
        activeZonesFile = nextZonesFile;
        loadZonesQuietly();
        if (rootChanged && acquired && !failed) {
            reload();
        }
    }

    private void loadZonesQuietly() {
        zonesLoaded = true;
        try {
            int loaded = zoneRegistry.loadFromFile(activeZonesFile);
            if (loaded > 0) {
                RemixClient.LOG.info("RTX Remix loaded {} custom atmosphere zones from {}.", loaded, activeZonesFile);
            }
        } catch (IOException error) {
            RemixClient.LOG.warn("Unable to load custom atmosphere zones from {}.", activeZonesFile, error);
        }
    }

    boolean ensureAcquired() {
        if (acquired) return true;
        if (failed) return false;
        if (!zonesLoaded) loadZonesQuietly();
        return acquireAll(Map.of());
    }

    /**
     * Releases all active handles first (forcing dxvk-remix to re-parse edited {@code .conf}
     * files on disk), re-discovers mod and world profiles, and preserves smooth strengths.
     */
    boolean reload() {
        if (backend == null) return false;
        Map<String, Float> preserved = new HashMap<>(layers.size());
        for (LiveLayer layer : layers.values()) {
            if (layer.current > 0f) preserved.put(layer.key, layer.current);
        }
        releaseAll();
        failed = false;
        loadZonesQuietly();
        return acquireAll(preserved);
    }

    private boolean acquireAll(Map<String, Float> preservedCurrent) {
        try {
            extractMissingBundledConfs(modConfRoot);
            // UnderwaterLook owns water.conf + setCameraMediumMaterial at priority 20000.
            addLayer("weather.thunder", "mc.weather.thunder", modConfRoot.resolve("weather/thunder.conf"), 5500f, 0.01f, false);
            addLayer("weather.rain", "mc.weather.rain", modConfRoot.resolve("weather/rain.conf"), 5000f, 0.01f, false);
            addLayer("time.night", "mc.time.night", modConfRoot.resolve("time/night.conf"), 4003f, 0.5f, false);
            addLayer("time.dusk", "mc.time.dusk", modConfRoot.resolve("time/dusk.conf"), 4002f, 0.5f, false);
            addLayer("time.day", "mc.time.day", modConfRoot.resolve("time/day.conf"), 4001f, 0.5f, false);
            addLayer("time.dawn", "mc.time.dawn", modConfRoot.resolve("time/dawn.conf"), 4000f, 0.5f, false);
            addLayer("volumetrics.settling", "mc.volumetrics.settling", modConfRoot.resolve("volumetrics/settling.conf"), 3100f, 0.01f, false);
            addLayer("view_distance", "mc.view_distance", modConfRoot.resolve("view_distance.conf"), 3000f, 0.01f, false);

            discoverSubdir(modConfRoot.resolve("zones"), "zone.", ZoneDefinition.ZONE_CHANNEL_PREFIX, 11000f, zoneLayers);
            discoverSubdir(modConfRoot.resolve("biomes"), "biome.", "mc.biome.", 6000f, biomeLayers);
            discoverSubdir(modConfRoot.resolve("dimensions"), "dim.", "mc.dim.", 7000f, dimensionLayers);

            if (worldConfRoot != null) {
                discoverSubdir(worldConfRoot.resolve("zones"), "world.zone.", ZoneDefinition.ZONE_CHANNEL_PREFIX, 11500f, zoneLayers);
                discoverSubdir(worldConfRoot.resolve("biomes"), "world.biome.", "mc.biome.", 6500f, biomeLayers);
                discoverSubdir(worldConfRoot.resolve("dimensions"), "world.dim.", "mc.dim.", 7500f, dimensionLayers);
            }

            for (LiveLayer layer : layers.values()) {
                if (!Files.isRegularFile(layer.file)) continue;
                try {
                    layer.handle = backend.acquire(layer.file.toAbsolutePath().toString(), layer.priority, layer.threshold);
                    Float prev = preservedCurrent.get(layer.key);
                    if (prev != null && prev > 0f) {
                        layer.current = prev;
                        backend.blend(layer.handle, prev, layer.threshold);
                        layer.lastSent = prev;
                    }
                } catch (RuntimeException | LinkageError error) {
                    RemixClient.LOG.warn("Skipping optional RTX config layer {}: {}", layer.key, error.getMessage());
                }
            }
            if (acquiredCount() == 0) {
                throw new IllegalStateException("No RTX config option-layers acquired");
            }
            acquired = true;
            RemixClient.LOG.info("RTX Remix acquired {} config option-layers ({} zones, {} biomes, {} dimensions).",
                    acquiredCount(), zoneLayers.size(), biomeLayers.size(), dimensionLayers.size());
            return true;
        } catch (IOException | RuntimeException | LinkageError error) {
            failed = true;
            releaseAll();
            RemixClient.LOG.warn("RTX Remix upstream config option-layers unavailable; falling back to WeatherLook.", error);
            return false;
        }
    }

    private void discoverSubdir(Path dir, String keyPrefix, String channelPrefix, float priority,
            List<LiveLayer> targetList) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (var stream = Files.list(dir)) {
            stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".conf"))
                    .sorted()
                    .forEach(p -> {
                        String fileName = p.getFileName().toString();
                        String stem = fileName.substring(0, fileName.length() - 5).toLowerCase(Locale.ROOT);
                        if (!ZoneDefinition.isValidStem(stem)) return;
                        String key = keyPrefix + stem;
                        LiveLayer layer = addLayer(key, channelPrefix + stem, p, priority, 0.01f, true);
                        targetList.add(layer);
                    });
        }
    }

    private LiveLayer addLayer(String key, String channel, Path file, float priority, float threshold, boolean smoothed) {
        boolean inert = isInertConfFile(file);
        var layer = new LiveLayer(key, channel, file, priority, threshold, smoothed, inert);
        layers.put(key, layer);
        return layer;
    }

    static boolean isInertConfFile(Path file) {
        if (file == null || !Files.isRegularFile(file)) return true;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.ISO_8859_1)) {
                if (ACTIVE_KEY_PATTERN.matcher(line).matches()) return false;
            }
        } catch (IOException ignored) {
            return true;
        }
        return true;
    }

    int acquiredCount() {
        int count = 0;
        for (LiveLayer layer : layers.values()) {
            if (layer.handle != 0) count++;
        }
        return count;
    }

    void update(boolean atmospheric, long worldTime, float rainStrength, float thunderStrength,
            boolean underwater, boolean inCave, String biomeKey, int renderDistanceChunks,
            boolean distantHorizonsActive, long nowNanos) {
        update(atmospheric, 0, 0.0, 64.0, 0.0, worldTime, rainStrength, thunderStrength,
                underwater, inCave, biomeKey, renderDistanceChunks, distantHorizonsActive, nowNanos);
    }

    void update(boolean atmospheric, int dimensionId, double eyeX, double eyeY, double eyeZ,
            long worldTime, float rainStrength, float thunderStrength,
            boolean underwater, boolean inCave, String biomeKey, int renderDistanceChunks,
            boolean distantHorizonsActive, long nowNanos) {
        update(atmospheric, dimensionId, "", eyeX, eyeY, eyeZ, worldTime, rainStrength, thunderStrength,
                underwater, inCave, biomeKey, renderDistanceChunks, distantHorizonsActive, nowNanos);
    }

    void update(boolean atmospheric, int dimensionId, String dimensionProfileChannel,
            double eyeX, double eyeY, double eyeZ,
            long worldTime, float rainStrength, float thunderStrength,
            boolean underwater, boolean inCave, String biomeKey, int renderDistanceChunks,
            boolean distantHorizonsActive, long nowNanos) {
        if (!ensureAcquired()) return;
        float dt = lastUpdateNanos == 0L ? 0.016f
                : Math.max(0f, Math.min(MAX_FRAME_DT, (nowNanos - lastUpdateNanos) * 1.0e-9f));
        lastUpdateNanos = nowNanos;

        float rain = atmospheric ? UpstreamSkyLights.clamp01(rainStrength) : 0f;
        float thunder = atmospheric ? UpstreamSkyLights.clamp01(thunderStrength) : 0f;
        TimeStrengths time = atmospheric ? timeLayerStrengths(worldTime) : TimeStrengths.ZERO;
        float viewDistStrength = distantHorizonsActive ? 0f : viewDistanceStrength(renderDistanceChunks);
        float autoCaveTarget = atmospheric && !underwater && inCave ? 1.0f : 0.0f;
        String activeBiomeChannel = atmospheric && biomeKey != null
                ? resolveBiomeChannel(biomeKey) : "";
        String activeDimChannel = "mc.dim." + dimensionId;
        String namedDimChannel = dimensionProfileChannel != null && !dimensionProfileChannel.isEmpty()
                ? "mc.dim." + dimensionProfileChannel.toLowerCase(Locale.ROOT) : "";
        Map<String, Float> customZoneWeights = underwater
                ? Map.of() : zoneRegistry.channelWeights(dimensionId, eyeX, eyeY, eyeZ);

        boolean moving = Math.abs(rain - lastRainTarget) > SEND_EPSILON
                || Math.abs(thunder - lastThunderTarget) > SEND_EPSILON;
        lastRainTarget = rain;
        lastThunderTarget = thunder;

        try {
            apply("weather.rain", rain, dt);
            apply("weather.thunder", thunder, dt);
            apply("time.dawn", time.dawn(), dt);
            apply("time.day", time.day(), dt);
            apply("time.dusk", time.dusk(), dt);
            apply("time.night", time.night(), dt);
            apply("view_distance", viewDistStrength, dt);

            for (LiveLayer zoneLayer : zoneLayers) {
                float target = customZoneWeights.getOrDefault(zoneLayer.channel, 0f);
                if ("mc.zone.cave".equals(zoneLayer.channel)) {
                    target = Math.max(target, autoCaveTarget);
                }
                if (apply(zoneLayer, target, dt) && !zoneLayer.inert) moving = true;
            }
            for (LiveLayer dimLayer : dimensionLayers) {
                float target = (dimLayer.channel.equals(activeDimChannel)
                        || (!namedDimChannel.isEmpty() && dimLayer.channel.equals(namedDimChannel))) ? 1.0f : 0.0f;
                if (apply(dimLayer, target, dt) && !dimLayer.inert) moving = true;
            }
            for (LiveLayer biomeLayer : biomeLayers) {
                float target = biomeLayer.channel.equals(activeBiomeChannel) ? 1.0f : 0.0f;
                if (apply(biomeLayer, target, dt) && !biomeLayer.inert) moving = true;
            }
            if (moving) {
                settlingHoldRemaining = SETTLING_HOLD_SECONDS;
            } else if (settlingHoldRemaining > 0f) {
                settlingHoldRemaining = Math.max(0f, settlingHoldRemaining - dt);
            }
            apply("volumetrics.settling", settlingHoldRemaining > 0f ? 1.0f : 0.0f, dt);
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            releaseAll();
            RemixClient.LOG.warn("RTX Remix upstream config option-layers failed during update.", error);
        }
    }

    String defineZone(String[] args, int offset, double x, double y, double z, int dimId) {
        try {
            if (!zonesLoaded) loadZonesQuietly();
            ZoneDefinition def = ZoneDefinition.parseArgs(args, offset, x, y, z, dimId);
            zoneRegistry.define(def);
            zoneRegistry.saveToFile(activeZonesFile);
            boolean hasConf = hasAcquiredChannel(def.channel());
            return "RTX Remix zone '" + def.name() + "' saved (" + def.channel()
                    + (hasConf ? ", profile active)." : ", no conf file yet — drop zones/"
                            + def.channelStem() + ".conf and run /rtxremix conf reload).");
        } catch (IllegalArgumentException | IOException error) {
            return "RTX Remix zone error: " + error.getMessage();
        }
    }

    String defineQuickZone(String name, String preset, double radius, double x, double y, double z, int dimId) {
        double inner = Math.max(2.0, Math.min(256.0, radius));
        double outer = inner * 1.4;
        String stem = preset == null || preset.isBlank() ? "warm_hall" : preset.trim().toLowerCase(Locale.ROOT);
        String[] args = {
                name,
                "--inner", String.format(Locale.ROOT, "%.1f", inner),
                "--outer", String.format(Locale.ROOT, "%.1f", outer),
                "--dim", Integer.toString(dimId),
                "--channel", stem
        };
        return defineZone(args, 0, x, y, z, dimId);
    }

    private String resolveBiomeChannel(String biomeKey) {
        String lower = biomeKey.toLowerCase(Locale.ROOT);
        String exact = "mc.biome." + lower;
        if (hasAcquiredChannel(exact)) return exact;
        if (lower.contains("desert") || lower.contains("dune") || lower.contains("oasis") || lower.contains("outback")) {
            return "mc.biome.desert";
        }
        if (lower.contains("mesa") || lower.contains("badland") || lower.contains("canyon") || lower.contains("red_rock")) {
            return "mc.biome.mesa";
        }
        if (lower.contains("snow") || lower.contains("ice") || lower.contains("frozen") || lower.contains("glacier")
                || lower.contains("alps") || lower.contains("tundra") || lower.contains("arctic") || lower.contains("cold")) {
            return "mc.biome.snow";
        }
        if (lower.contains("swamp") || lower.contains("bayou") || lower.contains("marsh") || lower.contains("bog")
                || lower.contains("fen") || lower.contains("sludge") || lower.contains("quagmire")) {
            return "mc.biome.swamp";
        }
        if (lower.contains("jungle") || lower.contains("tropical") || lower.contains("rainforest") || lower.contains("bamboo")) {
            return "mc.biome.jungle";
        }
        if (lower.contains("taiga") || lower.contains("pine") || lower.contains("spruce") || lower.contains("conifer")
                || lower.contains("boreal") || lower.contains("redwood")) {
            return "mc.biome.taiga";
        }
        return exact;
    }

    String removeZone(String name) {
        try {
            if (!zonesLoaded) loadZonesQuietly();
            ZoneDefinition removed = zoneRegistry.remove(name);
            if (removed == null) return "RTX Remix: zone '" + name + "' not found.";
            zoneRegistry.saveToFile(activeZonesFile);
            return "RTX Remix removed zone '" + removed.name() + "'.";
        } catch (IOException error) {
            return "RTX Remix zone error: " + error.getMessage();
        }
    }

    String listZones() {
        if (!zonesLoaded) loadZonesQuietly();
        List<ZoneDefinition> list = zoneRegistry.list();
        if (list.isEmpty()) {
            return "RTX Remix: 0 custom zones defined (bundled confs: cave, reactor, warm_hall).";
        }
        var sb = new StringBuilder("RTX Remix zones (").append(list.size()).append("): ");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(list.get(i).toCanonicalLine());
        }
        return sb.toString();
    }

    String statusSummary() {
        if (!active()) return "RTX Remix config layers inactive.";
        var sb = new StringBuilder("RTX Remix conf layers: ").append(acquiredCount())
                .append(" acquired (").append(zoneRegistry.size()).append(" custom zones). Active: ");
        boolean any = false;
        for (LiveLayer layer : layers.values()) {
            if (layer.handle == 0 || layer.current <= 0.001f) continue;
            if (any) sb.append(", ");
            sb.append(layer.key).append('=').append(String.format(Locale.ROOT, "%.2f", layer.current));
            any = true;
        }
        if (!any) sb.append("none");
        return sb.toString();
    }

    private boolean hasAcquiredChannel(String channel) {
        for (LiveLayer layer : layers.values()) {
            if (layer.handle != 0 && layer.channel.equals(channel)) return true;
        }
        return false;
    }

    /** Zeroes all dynamic layers when leaving a world (keeps handles acquired for fast re-entry). */
    void clearWorld() {
        if (!acquired || failed) return;
        lastUpdateNanos = 0L;
        settlingHoldRemaining = 0f;
        lastRainTarget = 0f;
        lastThunderTarget = 0f;
        for (LiveLayer layer : layers.values()) {
            layer.current = 0f;
            if (layer.handle != 0 && (Float.isNaN(layer.lastSent) || layer.lastSent != 0f)) {
                try {
                    backend.blend(layer.handle, 0f, layer.threshold);
                    layer.lastSent = 0f;
                } catch (RuntimeException ignored) {}
            }
        }
    }

    private boolean apply(String key, float target, float dt) {
        return apply(layers.get(key), target, dt);
    }

    private boolean apply(LiveLayer layer, float target, float dt) {
        if (layer == null || layer.handle == 0) return false;
        float next = layer.smoothed ? smoothStep(layer.current, target, dt) : target;
        boolean stillMoving = layer.smoothed && Math.abs(target - next) > SNAP_EPSILON;
        layer.current = next;
        if (Float.isNaN(layer.lastSent) || Math.abs(next - layer.lastSent) > SEND_EPSILON
                || ((next == 0f || next == 1f) && next != layer.lastSent)) {
            backend.blend(layer.handle, next, layer.threshold);
            layer.lastSent = next;
        }
        return stillMoving;
    }

    static float smoothStep(float current, float target, float dtSeconds) {
        float gap = target - current;
        if (Math.abs(gap) <= SNAP_EPSILON) return target;
        float factor = 1.0f - (float) Math.pow(0.5, SMOOTHING_FACTOR * Math.max(0f, dtSeconds));
        float next = current + gap * factor;
        return Math.abs(target - next) <= SNAP_EPSILON ? target : next;
    }

    static float viewDistanceStrength(int renderDistanceChunks) {
        int clamped = Math.max(2, Math.min(32, renderDistanceChunks));
        return (32.0f - clamped) / 30.0f;
    }

    /**
     * Exact port of upstream {@code ConfLayerDriver.timeLayerStrengths(long timeOfDay)}.
     * Holds one full-strength layer in steady windows and cross-fades across 1,000-tick boundaries.
     */
    static TimeStrengths timeLayerStrengths(long timeOfDay) {
        long tick = Math.floorMod(timeOfDay, DAY_LENGTH_TICKS);
        if (tick < DAWN_TO_DAY_END_TICK) {
            float day = smoothstep(tick, 0L, DAWN_TO_DAY_END_TICK);
            return new TimeStrengths(1.0f, day, 0.0f, 0.0f);
        }
        if (tick < DAY_TO_DUSK_START_TICK) {
            return new TimeStrengths(0.0f, 1.0f, 0.0f, 0.0f);
        }
        if (tick < DUSK_TICK) {
            float dusk = smoothstep(tick, DAY_TO_DUSK_START_TICK, DUSK_TICK);
            return new TimeStrengths(0.0f, 1.0f, dusk, 0.0f);
        }
        if (tick < DUSK_TO_NIGHT_END_TICK) {
            float night = smoothstep(tick, DUSK_TICK, DUSK_TO_NIGHT_END_TICK);
            return new TimeStrengths(0.0f, 0.0f, 1.0f, night);
        }
        if (tick < NIGHT_TO_DAWN_START_TICK) {
            return new TimeStrengths(0.0f, 0.0f, 0.0f, 1.0f);
        }
        float transition = smoothstep(tick, NIGHT_TO_DAWN_START_TICK, DAY_LENGTH_TICKS);
        return new TimeStrengths(1.0f, 0.0f, 0.0f, 1.0f - transition);
    }

    private static float smoothstep(long tick, long start, long end) {
        float t = (float) (tick - start) / (float) (end - start);
        t = Math.max(0f, Math.min(1f, t));
        return t * t * (3.0f - 2.0f * t);
    }

    static void extractMissingBundledConfs(Path targetRoot) throws IOException {
        for (String rel : BUNDLED_CONFS) {
            Path dest = targetRoot.resolve(rel);
            if (Files.isRegularFile(dest)) continue;
            try (InputStream in = UpstreamProfileDriver.class.getResourceAsStream(RESOURCE_ROOT + rel)) {
                if (in == null) continue;
                Files.createDirectories(dest.getParent());
                Files.copy(in, dest);
            }
        }
    }

    void releaseAll() {
        for (LiveLayer layer : layers.values()) {
            if (layer.handle != 0) {
                try { backend.release(layer.handle); } catch (RuntimeException ignored) {}
                layer.handle = 0;
            }
            layer.current = 0f;
            layer.lastSent = Float.NaN;
        }
        layers.clear();
        biomeLayers.clear();
        zoneLayers.clear();
        dimensionLayers.clear();
        acquired = false;
        lastUpdateNanos = 0L;
        settlingHoldRemaining = 0f;
    }

    @Override
    public void close() {
        releaseAll();
    }
}
