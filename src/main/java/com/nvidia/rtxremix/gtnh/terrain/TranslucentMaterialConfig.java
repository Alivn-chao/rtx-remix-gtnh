package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.core.TranslucentFallbackPolicy;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import com.nvidia.rtxremix.core.TranslucentSurface;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Loads user and modpack overrides from {@code config/rtxremixgtnh-translucent.properties}
 * and merges them onto {@link TranslucentMaterialRegistry#defaults()}.
 *
 * <p>Uses {@code key=value} line parsing (rather than {@link Properties#load}) so Minecraft
 * namespaced IDs such as {@code bartworks:BW_TieredGlass@0} do not require escaping colons.
 * Malformed keys or out-of-range optical values are logged and skipped without crashing
 * the client or invalidating other valid overrides.
 */
public final class TranslucentMaterialConfig {
    public static final String FILE_NAME = "config/rtxremixgtnh-translucent.properties";
    private static final Logger LOG = LogManager.getLogger("RTXRemixGTNH");

    private TranslucentMaterialConfig() {}

    public static TranslucentMaterialRegistry load(Path gameDirectory) {
        if (gameDirectory == null) return TranslucentMaterialRegistry.defaults();
        Path file = gameDirectory.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) return TranslucentMaterialRegistry.defaults();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return parse(reader);
        } catch (IOException error) {
            LOG.warn("Unable to read {}. Using default translucent material profiles.", file, error);
            return TranslucentMaterialRegistry.defaults();
        }
    }

    public static TranslucentMaterialRegistry parse(Reader reader) throws IOException {
        var entries = new LinkedHashMap<String, String>();
        var buffered = reader instanceof BufferedReader br ? br : new BufferedReader(reader);
        String line;
        while ((line = buffered.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                LOG.warn("Ignoring malformed translucent config line without '=': {}", trimmed);
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            if (!key.isEmpty()) entries.put(key, value);
        }
        return parse(entries);
    }

    public static TranslucentMaterialRegistry parse(Properties props) {
        var entries = new LinkedHashMap<String, String>();
        for (String name : props.stringPropertyNames()) {
            entries.put(name, props.getProperty(name));
        }
        return parse(entries);
    }

    public static TranslucentMaterialRegistry parse(Map<String, String> entries) {
        var defaults = TranslucentMaterialRegistry.defaults();
        var builder = TranslucentMaterialRegistry.builder();

        if (entries.containsKey("respectResourcePack")) {
            builder.respectResourcePack(Boolean.parseBoolean(entries.get("respectResourcePack").trim()));
        }
        if (entries.containsKey("thinWallGlassPanes")) {
            builder.thinWallGlassPanes(Boolean.parseBoolean(entries.get("thinWallGlassPanes").trim()));
        }
        if (entries.containsKey("enableIndustrialGlass")) {
            builder.industrialGlassEnabled(Boolean.parseBoolean(entries.get("enableIndustrialGlass").trim()));
        }

        // 1. Collect profile overrides & custom profile definitions: profile.<id>.<field>
        var profileFields = new LinkedHashMap<String, Map<String, String>>();
        for (var entry : entries.entrySet()) {
            String name = entry.getKey();
            if (!name.startsWith("profile.")) continue;
            int lastDot = name.lastIndexOf('.');
            if (lastDot <= "profile.".length()) continue;
            String id = name.substring("profile.".length(), lastDot).trim().toLowerCase(Locale.ROOT);
            String field = name.substring(lastDot + 1).trim().toLowerCase(Locale.ROOT);
            if (id.isEmpty() || field.isEmpty()) continue;
            profileFields.computeIfAbsent(id, ignored -> new LinkedHashMap<>())
                    .put(field, entry.getValue().trim());
        }

        var definedProfiles = new LinkedHashSet<>(defaults.profiles().keySet());
        for (var entry : profileFields.entrySet()) {
            String id = entry.getKey();
            var base = defaults.profile(id);
            try {
                var built = buildProfile(id, base, entry.getValue());
                builder.putProfile(built);
                definedProfiles.add(id);
            } catch (IllegalArgumentException error) {
                LOG.warn("Ignoring invalid translucent profile '{}': {}", id, error.getMessage());
            }
        }

        // 2. Apply block rules: rule.<modid>:<block>[@meta|@min-max] = <profileId> | host_raster | cutout | disabled
        for (var entry : entries.entrySet()) {
            String name = entry.getKey();
            if (!name.startsWith("rule.")) continue;
            String spec = name.substring("rule.".length()).trim();
            String target = entry.getValue().trim();
            try {
                applyBlockRule(builder, spec, target, definedProfiles);
            } catch (IllegalArgumentException error) {
                LOG.warn("Ignoring invalid translucent block rule '{}={}': {}", name, target, error.getMessage());
            }
        }

        // 3. Apply fluid rules: fluid.<fluidName> = <profileId> | host_raster
        for (var entry : entries.entrySet()) {
            String name = entry.getKey();
            if (!name.startsWith("fluid.")) continue;
            String fluid = name.substring("fluid.".length()).trim();
            String target = entry.getValue().trim().toLowerCase(Locale.ROOT);
            if (fluid.isEmpty()) continue;
            if ("host_raster".equals(target) || "disabled".equals(target)) {
                builder.putFluidRule(fluid, null);
            } else if (definedProfiles.contains(target)) {
                builder.putFluidRule(fluid, target);
            } else {
                LOG.warn("Ignoring translucent fluid rule '{}' referencing unknown profile '{}'.", fluid, target);
            }
        }

        return builder.build();
    }

    private static TranslucentMaterialProfile buildProfile(String id, TranslucentMaterialProfile base,
            Map<String, String> fields) {
        float ior = base != null ? base.surface().refractiveIndex() : TranslucentMaterialProfile.GLASS_IOR;
        float r = base != null ? base.surface().red() : 0.97f;
        float g = base != null ? base.surface().green() : 0.97f;
        float b = base != null ? base.surface().blue() : 0.97f;
        float distance = base != null ? base.surface().measurementDistance() : 0.35f;
        float thinWall = base != null ? base.surface().thinWallThickness() : 0f;
        boolean diffuseLayer = base != null && base.surface().diffuseLayer();
        boolean atlasTrans = base == null || base.sampleAtlasTransmittance();
        boolean atlasNormal = base == null || base.sampleAtlasNormal();
        boolean atlasEmission = base != null && base.sampleAtlasEmission();
        float roughness = base != null ? base.requestedRoughness() : 0f;
        int filterMode = base != null ? base.filterMode() : 0;
        var fallback = base != null ? base.fallbackPolicy() : TranslucentFallbackPolicy.HOST_RASTER;

        if (fields.containsKey("ior")) ior = Float.parseFloat(fields.get("ior"));
        if (fields.containsKey("transmittancecolor")) {
            float[] rgb = parseColor(fields.get("transmittancecolor"));
            r = rgb[0];
            g = rgb[1];
            b = rgb[2];
        }
        if (fields.containsKey("measurementdistance")) distance = Float.parseFloat(fields.get("measurementdistance"));
        if (fields.containsKey("thinwallthickness")) thinWall = Float.parseFloat(fields.get("thinwallthickness"));
        if (fields.containsKey("diffuselayer")) diffuseLayer = Boolean.parseBoolean(fields.get("diffuselayer"));
        if (fields.containsKey("sampleatlastransmittance")) atlasTrans = Boolean.parseBoolean(fields.get("sampleatlastransmittance"));
        if (fields.containsKey("sampleatlasnormal")) atlasNormal = Boolean.parseBoolean(fields.get("sampleatlasnormal"));
        if (fields.containsKey("sampleatlasemission")) atlasEmission = Boolean.parseBoolean(fields.get("sampleatlasemission"));
        if (fields.containsKey("roughness")) roughness = Float.parseFloat(fields.get("roughness"));
        if (fields.containsKey("filtermode")) filterMode = parseFilterMode(fields.get("filtermode"));
        if (fields.containsKey("fallback")) fallback = TranslucentFallbackPolicy.valueOf(fields.get("fallback").toUpperCase(Locale.ROOT));

        MaterialClass materialClass = thinWall > 0f ? MaterialClass.THIN_TRANSLUCENT : MaterialClass.PHYSICAL_TRANSLUCENT;
        if (fields.containsKey("class")) {
            materialClass = MaterialClass.valueOf(fields.get("class").toUpperCase(Locale.ROOT));
        }

        var surface = new TranslucentSurface(ior, r, g, b, distance, thinWall, diffuseLayer);
        return new TranslucentMaterialProfile(id, materialClass, surface,
                atlasTrans, atlasNormal, atlasEmission, roughness, filterMode, fallback);
    }

    private static void applyBlockRule(TranslucentMaterialRegistry.Builder builder, String spec, String target,
            LinkedHashSet<String> definedProfiles) {
        String blockName = spec;
        int minMeta = -1;
        int maxMeta = -1;
        int at = spec.indexOf('@');
        if (at >= 0) {
            blockName = spec.substring(0, at);
            String metaSpec = spec.substring(at + 1);
            int dash = metaSpec.indexOf('-');
            if (dash >= 0) {
                minMeta = Integer.parseInt(metaSpec.substring(0, dash));
                maxMeta = Integer.parseInt(metaSpec.substring(dash + 1));
            } else {
                minMeta = maxMeta = Integer.parseInt(metaSpec);
            }
        }
        if (blockName.isBlank()) throw new IllegalArgumentException("Empty block registry name");

        String normalizedTarget = target.toLowerCase(Locale.ROOT);
        if ("disabled".equals(normalizedTarget) || "host_raster".equals(normalizedTarget)) {
            builder.addRule(new TranslucentMaterialRegistry.BlockRule(
                    blockName, minMeta, maxMeta, MaterialClass.ALPHA_BLEND, null,
                    TranslucentMaterialRegistry.GeometryKind.CUSTOM_CTM_HOST_FALLBACK, 1,
                    TranslucentFallbackPolicy.HOST_RASTER, true));
            return;
        }
        if ("cutout".equals(normalizedTarget)) {
            builder.addRule(new TranslucentMaterialRegistry.BlockRule(
                    blockName, minMeta, maxMeta, MaterialClass.CUTOUT, null,
                    TranslucentMaterialRegistry.GeometryKind.EXCLUDED_NON_TRANSLUCENT, 0,
                    TranslucentFallbackPolicy.CUTOUT, true));
            return;
        }

        // Optional syntax: <profileId>[:pane|:cube|:pass0|:pass1]
        String[] tokens = normalizedTarget.split("\\s+");
        String profileId = tokens[0];
        if (!definedProfiles.contains(profileId)) {
            throw new IllegalArgumentException("Unknown translucent profile: " + profileId);
        }
        var geometryKind = TranslucentMaterialRegistry.GeometryKind.FULL_CUBE;
        int renderPass = 1;
        for (int i = 1; i < tokens.length; i++) {
            switch (tokens[i]) {
                case "pane" -> geometryKind = TranslucentMaterialRegistry.GeometryKind.CONNECTED_PANE;
                case "cube" -> geometryKind = TranslucentMaterialRegistry.GeometryKind.FULL_CUBE;
                case "fluid" -> geometryKind = TranslucentMaterialRegistry.GeometryKind.FLUID_SURFACE;
                case "pass0" -> renderPass = 0;
                case "pass1" -> renderPass = 1;
                default -> throw new IllegalArgumentException("Unknown rule modifier: " + tokens[i]);
            }
        }
        builder.addRule(new TranslucentMaterialRegistry.BlockRule(
                blockName, minMeta, maxMeta, MaterialClass.PHYSICAL_TRANSLUCENT, profileId,
                geometryKind, renderPass, TranslucentFallbackPolicy.HOST_RASTER, true));
    }

    /**
     * Parses either sRGB hex {@code #RRGGBB} (converted to linear transmittance) or
     * linear comma-separated floats {@code r,g,b}.
     */
    static float[] parseColor(String value) {
        if (value.startsWith("#") && value.length() == 7) {
            int rgb = Integer.parseInt(value.substring(1), 16);
            return new float[] {
                    TranslucentMaterialProfile.srgbToLinear(((rgb >>> 16) & 0xFF) / 255f),
                    TranslucentMaterialProfile.srgbToLinear(((rgb >>> 8) & 0xFF) / 255f),
                    TranslucentMaterialProfile.srgbToLinear((rgb & 0xFF) / 255f)
            };
        }
        String[] parts = value.split(",");
        if (parts.length != 3) {
            throw new IllegalArgumentException("Color must be #RRGGBB or r,g,b: " + value);
        }
        return new float[] {
                Float.parseFloat(parts[0].trim()),
                Float.parseFloat(parts[1].trim()),
                Float.parseFloat(parts[2].trim())
        };
    }

    private static int parseFilterMode(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "0", "nearest" -> 0;
            case "1", "linear" -> 1;
            default -> throw new IllegalArgumentException("Invalid filterMode: " + value);
        };
    }

    public static String defaultConfigTemplate() {
        return """
                # RTX Remix GTNH physical translucent material configuration
                # Resource pack textures and LabPBR _n/_s sidecars take precedence by default.
                respectResourcePack=true
                # Use volumetric 1/8-block geometry for panes (false) or single-sheet thin-wall mode (true).
                thinWallGlassPanes=false
                # Enable GTNH 2.9.0 industrial glass profiles (GregTech / BartWorks / IC2).
                enableIndustrialGlass=true

                # Example profile override (linear r,g,b or #RRGGBB sRGB hex):
                # profile.vanilla:clear_glass.ior=1.50
                # profile.vanilla:ice.ior=1.31
                # profile.vanilla:ice.measurementDistance=0.85

                # Example custom mod glass rule:
                # rule.botania:manaGlass=gtnh:gt_exotic_glass cube pass1
                # Example disable rule (keep host OpenGL rasterization):
                # rule.bartworks:BW_TieredGlass@0=host_raster
                """;
    }
}
