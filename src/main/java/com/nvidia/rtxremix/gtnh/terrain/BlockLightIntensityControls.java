package com.nvidia.rtxremix.gtnh.terrain;

import org.apache.logging.log4j.LogManager;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;

/**
 * User-controlled per-category intensity multipliers for GTNH block and held
 * dynamic lights, persisted in {@code config/rtxremixgtnh-blocklights.properties}.
 */
public final class BlockLightIntensityControls {
    public static final float DEFAULT_MULTIPLIER = 1.0f;
    public static final float MIN_MULTIPLIER = 0.0f;
    public static final float MAX_MULTIPLIER = 5.0f;
    public static final int MIN_PERCENT = 0;
    public static final int MAX_PERCENT = 500;
    public static final int DEFAULT_PERCENT = 100;

    public enum Category {
        TORCH("torch"),
        FURNACE("furnace"),
        LAVA("lava"),
        GLOWSTONE("glowstone"),
        DECORATIVE("decorative"),
        MICROBLOCK("microblock"),
        GENERIC("generic"),
        HELD("held");

        private final String key;

        Category(String key) {
            this.key = key;
        }

        public String key() { return key; }

        public String langKey() { return "rtxremix.gui.blocklight." + key; }
    }

    private static final float[] MULTIPLIERS = new float[Category.values().length];
    private static final AtomicLong GENERATION = new AtomicLong(1L);
    private static volatile Path configFile;

    static {
        for (int i = 0; i < MULTIPLIERS.length; i++) MULTIPLIERS[i] = DEFAULT_MULTIPLIER;
    }

    private BlockLightIntensityControls() {}

    public static synchronized void load(Path gameDirectory) {
        configFile = gameDirectory.resolve("config/rtxremixgtnh-blocklights.properties");
        var loaded = new EnumMap<Category, Float>(Category.class);
        for (Category c : Category.values()) loaded.put(c, DEFAULT_MULTIPLIER);
        if (Files.isRegularFile(configFile)) {
            var props = new Properties();
            try (var in = Files.newInputStream(configFile)) {
                props.load(in);
                for (Category c : Category.values()) {
                    String raw = props.getProperty(c.key());
                    if (raw == null) continue;
                    try {
                        float parsed = Float.parseFloat(raw.trim());
                        if (Float.isFinite(parsed)) {
                            loaded.put(c, clamp(parsed));
                        }
                    } catch (NumberFormatException ignored) {}
                }
            } catch (IOException error) {
                LogManager.getLogger("RTXRemixGTNH").warn("Unable to load block light intensity settings.", error);
            }
        }
        applyAll(loaded);
    }

    public static synchronized void save(Map<Category, Float> updated) throws IOException {
        applyAll(updated);
        Path file = configFile;
        if (file == null) return;
        Files.createDirectories(file.getParent());
        var props = new Properties();
        for (Category c : Category.values()) {
            float value = get(c);
            if (Math.abs(value - DEFAULT_MULTIPLIER) > 1e-4f) {
                props.setProperty(c.key(), String.format(Locale.ROOT, "%.2f", value));
            }
        }
        Path staging = Files.createTempFile(file.getParent(), "rtxremixgtnh-blocklights", ".tmp");
        try {
            try (var out = Files.newOutputStream(staging)) {
                props.store(out, "RTX Remix per-category block light intensity multipliers");
            }
            try {
                Files.move(staging, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(staging, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    public static void applyAll(Map<Category, Float> values) {
        boolean changed = false;
        for (Category c : Category.values()) {
            float next = clamp(values.getOrDefault(c, DEFAULT_MULTIPLIER));
            if (Float.compare(MULTIPLIERS[c.ordinal()], next) != 0) {
                MULTIPLIERS[c.ordinal()] = next;
                changed = true;
            }
        }
        if (changed) GENERATION.incrementAndGet();
    }

    public static void set(Category category, float multiplier) {
        float clamped = clamp(multiplier);
        if (Float.compare(MULTIPLIERS[category.ordinal()], clamped) != 0) {
            MULTIPLIERS[category.ordinal()] = clamped;
            GENERATION.incrementAndGet();
        }
    }

    public static void resetDefaults() {
        var defaults = new EnumMap<Category, Float>(Category.class);
        for (Category c : Category.values()) defaults.put(c, DEFAULT_MULTIPLIER);
        applyAll(defaults);
    }

    public static Map<Category, Float> snapshot() {
        var copy = new EnumMap<Category, Float>(Category.class);
        for (Category c : Category.values()) copy.put(c, MULTIPLIERS[c.ordinal()]);
        return copy;
    }

    public static float get(Category category) {
        return MULTIPLIERS[category.ordinal()];
    }

    public static int getPercent(Category category) {
        return Math.round(get(category) * 100.0f);
    }

    public static long generation() {
        return GENERATION.get();
    }

    public static float clamp(float value) {
        if (!Float.isFinite(value)) return DEFAULT_MULTIPLIER;
        return Math.max(MIN_MULTIPLIER, Math.min(MAX_MULTIPLIER, value));
    }

    static Category categoryFor(BlockLights.Emitter emitter) {
        if (emitter == null) return Category.GENERIC;
        return switch (emitter) {
            case TORCH -> Category.TORCH;
            case FURNACE_FACE -> Category.FURNACE;
            case LAVA, LAVA_FACE -> Category.LAVA;
            case GLOWSTONE_FACE -> Category.GLOWSTONE;
            case DECORATIVE_FACE, LAMP_FACE -> Category.DECORATIVE;
            case MULTIPART, MICROBLOCK_FACE -> Category.MICROBLOCK;
            case GENERIC, RULE -> Category.GENERIC;
        };
    }

    static float multiplierFor(BlockLights.Emitter emitter) {
        return get(categoryFor(emitter));
    }
}
