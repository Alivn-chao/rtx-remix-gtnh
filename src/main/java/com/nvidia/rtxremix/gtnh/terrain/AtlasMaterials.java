package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.RemixTextureStore;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.mixin.TextureMapAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.util.IIcon;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.IBlockAccess;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryUtil;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/** Maps LabPBR sidecars to the same UV space as Minecraft's block atlas. */
@Lwjgl3Aware
final class AtlasMaterials implements AutoCloseable {
    private static final byte[] LINEAR_EMISSION_TO_SRGB = emissionSamples();
    private static final int INDICATOR_STRENGTH = 40;
    private static final int AE2_SURFACE_STRENGTH = 48;
    private static final int AE2_CHANNEL_STRENGTH = 44;
    private static final int AE2_CABLE_STRENGTH = 24;
    private static final int COIL_STRENGTH = 24;
    private static final int ANTIBLOCK_STRENGTH = 40;
    private static final int PROJECT_RED_LAMP_STRENGTH = 56;
    private static final int AE2_BRIGHT_SCREEN_LEVEL = 6;
    private static final int AE2_MEDIUM_SCREEN_LEVEL = 3;
    private static final int AE2_COLORED_SCREEN_LEVEL = 2;
    // Match the alpha authored in NVIDIA's default glowstone LabPBR texture.
    private static final int GLOWSTONE_STRENGTH = 120;
    // The 1.7.10 map uses the dark palette entries for the backing stone.
    private static final int GLOWSTONE_STONE_PEAK = 124;
    private static final int GLOWSTONE_STONE_STRENGTH = 36;
    private static final byte[] SRGB_ATLAS_INPUT = new byte[256];
    static {
        for (int channel = 0; channel < SRGB_ATLAS_INPUT.length; channel++) {
            SRGB_ATLAS_INPUT[channel] = (byte) Math.round(255 * BlockLightColor.encodeSrgb(channel / 255.0));
        }
    }
    private static final Pattern PROJECT_RED_LAMP = Pattern.compile("lighting/lamp(?:on|off)/(?:[0-9]|1[0-5])");
    private static final Pattern LIT_COIL_CTM = Pattern.compile("/?mcpatcher/ctm/coils/[^/]+/1[01](?:\\.png)?");
    private static final Pattern BASIC_MACHINE_PANEL =
            Pattern.compile("basicmachines/[^/]+/overlay_(?:front|top|side|bottom)(?:_active)?(?:_glow)?");
    private static final int GT_OPAQUE_BASE_MIN_ALPHA = 250;
    private static final boolean LOAD_LAB_PBR = !Boolean.getBoolean("rtxremix.gtnh.disableLabPbr");
    private static final int MAX_PBR_ATLAS_SIDE = Math.max(1024, Math.min(8192,
            Integer.getInteger("rtxremix.gtnh.maxPbrAtlas", 4096)));
    private final RemixTextureStore textures;
    private final Map<Long, IndicatorTile> animatedIndicators = new HashMap<>();
    private static final int ATLAS_CELL = 32;
    private final Map<Long, List<LampSprite>> lamps = new HashMap<>();
    private final Map<Long, List<FoliageSprite>> foliage = new HashMap<>();
    private final Map<Long, List<DecalSprite>> decalSprites = new HashMap<>();
    private final Map<Long, List<Ae2Sprite>> ae2Sprites = new HashMap<>();
    private boolean hasSpriteDecals;
    private final Map<IIcon, BlockLightColor.Sample> lightColors = new IdentityHashMap<>();
    private int atlasWidth;
    private int atlasHeight;
    private long normal;
    private long roughness;
    private long metallic;
    private long emission;

    AtlasMaterials(RemixTextureStore textures) {
        this.textures = textures;
    }

    void load(Minecraft game, int atlasWidth, int atlasHeight, LongSupplier nextHash, ByteBuffer albedo,
            boolean loadProceduralRelief) {
        this.atlasWidth = atlasWidth;
        this.atlasHeight = atlasHeight;
        var accessor = (TextureMapAccessor) game.getTextureMapBlocks();
        int width = Math.min(atlasWidth, MAX_PBR_ATLAS_SIDE);
        int height = Math.min(atlasHeight, MAX_PBR_ATLAS_SIDE);
        boolean loadAuthoredPbr = LOAD_LAB_PBR;
        try (var pixels = new Channels(width, height)) {
            int authored = 0;
            int generated = 0;
            int indicators = 0;
            int lampSprites = 0;
            int paddedLeafPixels = 0;
            for (var sprite : accessor.remixGtnh$sprites().values()) {
                var id = new ResourceLocation(sprite.getIconName());
                if (!"missingno".equals(id.getResourcePath())) {
                    indexDecalSprite(sprite, id, albedo);
                    var light = BlockLightColor.sample(albedo, atlasWidth, atlasHeight, sprite.getOriginX(), sprite.getOriginY(),
                            sprite.getIconWidth(), sprite.getIconHeight());
                    if (light != null) lightColors.put(sprite, light);
                }
                var layer = foliageLayer(id.getResourceDomain(), id.getResourcePath());
                if (layer != null) indexFoliage(sprite, layer);
                var finish = GlassFinish.sprite(id);
                var normalMap = shouldReadNormal(loadAuthoredPbr, finish) ? read(game, id, "_n") : null;
                var glassNormal = finish != null && finish.hasDefaultNormal() ? finish : null;
                var specular = shouldReadSpecular(loadAuthoredPbr, id.getResourceDomain())
                        ? read(game, id, "_s") : null;
                boolean authoredEmission = hasAuthoredEmission(specular);
                var ae2 = ae2Face(id.getResourceDomain(), id.getResourcePath(), authoredEmission);
                if (ae2 != null) indexAe2Sprite(sprite, ae2);
                var relief = loadProceduralRelief || isProjectRedLamp(id) ? fallback(id) : null;
                var mask = emissionMask(id, specular);
                boolean hasMask = mask != EmissionMask.NONE;
                if (normalMap == null && specular == null && relief == null && glassNormal == null && !hasMask) continue;
                boolean animated = hasMask && sprite.getFrameCount() > 1;
                BufferedImage indicatorImage = hasMask && !animated && !mask.isLampSurface()
                        && mask != EmissionMask.HEATING_COIL ? read(game, id, "") : null;
                paddedLeafPixels += pixels.blit(sprite, atlasWidth, atlasHeight, normalMap, specular, loadAuthoredPbr, albedo, relief, glassNormal, mask,
                        indicatorImage);
                if (hasMask) {
                    indicators++;
                    if (animated) {
                        var tile = IndicatorTile.of(sprite, atlasWidth, atlasHeight, width, height, mask);
                        if (tile.width() > 0 && tile.height() > 0) {
                            animatedIndicators.put(tileKey(sprite.getOriginX(), sprite.getOriginY()), tile);
                        }
                    }
                    if (!mask.isLampSurface() && (!animated || mask == EmissionMask.HEATING_COIL)) {
                        var sources = measureLamps(sprite, albedo, indicatorImage, mask);
                        if (!sources.isEmpty() || mask == EmissionMask.HEATING_COIL) {
                            indexLamps(sprite, sources, mask);
                            lampSprites++;
                        }
                        if (mask == EmissionMask.ASSEMBLER) {
                            LogManager.getLogger("RTXRemixGTNH").info("RTX Remix measured {} luminous regions on {}.",
                                    sources.size(), id);
                        }
                    }
                }
                if (normalMap != null || specular != null) authored++;
                if ((relief != null && (normalMap == null || specular == null))
                        || (glassNormal != null && normalMap == null)) generated++;
            }
            if (authored == 0 && generated == 0 && indicators == 0) return;
            if (pixels.normal != null) {
                normal = upload(pixels.normal, width, height, nextHash.getAsLong(), TextureFormat.RGBA8_UNORM, TexturePurpose.NORMAL_DX);
            }
            if (pixels.roughness != null) {
                roughness = upload(pixels.roughness, width, height, nextHash.getAsLong(), TextureFormat.R8_UNORM, TexturePurpose.DATA);
                metallic = upload(pixels.metallic, width, height, nextHash.getAsLong(), TextureFormat.R8_UNORM, TexturePurpose.DATA);
            }
            if (pixels.emission != null) {
                emission = upload(pixels.emission, width, height, nextHash.getAsLong(), TextureFormat.RGBA8_SRGB, TexturePurpose.COLOR);
            }
            LogManager.getLogger("RTXRemixGTNH").info("RTX Remix atlas materials: {} authored LabPBR sprites, {} with generated surface detail.",
                    authored, generated);
            if (paddedLeafPixels != 0) {
                LogManager.getLogger("RTXRemixGTNH").info("RTX Remix filled RGB behind {} transparent leaf pixels.", paddedLeafPixels);
            }
            if (indicators != 0) {
                LogManager.getLogger("RTXRemixGTNH").info("RTX Remix prepared {} emissive sprite masks ({} animated, {} static lights).",
                        indicators, animatedIndicators.size(), lampSprites);
            }
        }
    }

    boolean hasProjectRedEmission(Block block, IBlockAccess world, int x, int y, int z) {
        if (emission == 0) return false;
        try {
            var icon = block.getIcon(world, x, y, z, 1);
            return icon != null && isLitProjectRedLamp(new ResourceLocation(icon.getIconName()));
        } catch (RuntimeException | LinkageError unavailable) {
            // Unknown replacement icons can keep the original light.
            return false;
        }
    }

    BlockLightColor lightColor(Block block, IBlockAccess world, int x, int y, int z) {
        try {
            BlockLightColor.Sample brightest = null;
            for (int side = 0; side < 6; side++) {
                var sample = lightColors.get(block.getIcon(world, x, y, z, side));
                if (sample != null && (brightest == null || sample.brightness() > brightest.brightness())) brightest = sample;
            }
            if (brightest == null) return null;
            return brightest.color().tinted(block.colorMultiplier(world, x, y, z));
        } catch (RuntimeException | LinkageError unavailable) {
            // Some mod renderers only provide an icon inside their own rendering callbacks.
            return null;
        }
    }

    BlockLightColor lightColor(Block block, int meta) {
        BlockLightColor.Sample brightest = null;
        for (int side = 0; side < 6; side++) {
            var sample = lightColors.get(block.getIcon(side, meta));
            if (sample != null && (brightest == null || sample.brightness() > brightest.brightness())) brightest = sample;
        }
        return brightest == null ? null : brightest.color().tinted(block.getRenderColor(meta));
    }

    static boolean isMachineIndicator(String domain, String path) {
        String name = path.toLowerCase(Locale.ROOT);
        if (isGregTechDomain(domain)) {
            return (name.startsWith("basicmachines/") || name.startsWith("iconsets/")
                    || name.startsWith("tileentities/")) && name.endsWith("_glow");
        }
        if (!domain.equals("appliedenergistics2")) return false;
        return isAe2ControllerLight(name);
    }

    private static boolean isAe2ControllerLight(String name) {
        return switch (name) {
            case "blockcontrollerlights", "blockcontrollercolumnlights", "blockcreativeenergycontrollerlights",
                    "blockcreativeenergycontrollercolumnlights" -> true;
            default -> name.startsWith("blockcontrollerlights_")
                    || name.startsWith("blockcontrollercolumnlights_")
                    || name.startsWith("blockcreativeenergycontrollerlights_")
                    || name.startsWith("blockcreativeenergycontrollercolumnlights_");
        };
    }

    private static boolean isAe2ControllerConflict(String name) {
        return switch (name) {
            case "blockcontrollerconflict", "blockcontrollercolumnconflict",
                    "blockcreativeenergycontrollerconflict", "blockcreativeenergycontrollercolumnconflict" -> true;
            default -> false;
        };
    }

    private static boolean isAe2ControllerPoweredBase(String name) {
        String base = name.startsWith("controller/") ? name.substring("controller/".length()) : name;
        return switch (base) {
            case "blockcontrollerpowered", "blockcontrollercolumnpowered",
                    "blockcreativeenergycontrollerpowered", "blockcreativeenergycontrollercolumnpowered" -> true;
            default -> base.startsWith("blockcontrollerpowered_")
                    || base.startsWith("blockcontrollercolumnpowered_")
                    || base.startsWith("blockcreativeenergycontrollerpowered_")
                    || base.startsWith("blockcreativeenergycontrollercolumnpowered_");
        };
    }

    static boolean isAe2ColoredEmissive(String domain, String path) {
        if (!domain.equals("appliedenergistics2")) return false;
        String name = path.toLowerCase(Locale.ROOT);
        if (name.startsWith("blockenergycell") || name.startsWith("blockdenseenergycell")) {
            char last = name.charAt(name.length() - 1);
            return last >= '1' && last <= '7';
        }
        return switch (name) {
            case "blockcontrollerconflict", "blockcontrollercolumnconflict",
                    "blockcreativeenergycontrollerconflict", "blockcreativeenergycontrollercolumnconflict",
                    "blockmolecularassemblerlights",
                    "blockspatialpylon_red", "blockspatialpylon_end_red", "blockspatialpylon_spanned_red",
                    "blockspatialpylon_dim", "blockspatialpylon_end_dim", "blockspatialpylon_spanned_dim",
                    "blockqringcornerlight", "blockqringedgelight",
                    "blockidentityannihilationplaneon" -> true;
            default -> false;
        };
    }

    static boolean isAe2WhiteMaskEmissive(String domain, String path) {
        if (!domain.equals("appliedenergistics2")) return false;
        String name = path.toLowerCase(Locale.ROOT);
        if (name.equals("blockwirelesson") || name.equals("blockioporttoplights")) return true;
        return false;
    }

    private static int smartCableLayer(String name) {
        if (name.length() != "mecablesmart00".length() || !name.startsWith("mecablesmart")) return 0;
        char group = name.charAt(12), level = name.charAt(13);
        return (group == '0' || group == '1') && level >= '0' && level <= '4' ? group - '0' + 1 : 0;
    }

    static int ae2TintedEmissionLevel(String domain, String path) {
        if (!domain.equals("appliedenergistics2")) return 0;
        String name = path.toLowerCase(Locale.ROOT);
        if (name.equals("partmonitorsidesstatuslights")
                || name.equals("blockinterfacestatuslights")
                || name.equals("blockioportsidelights")
                || name.equals("blockspatialioportsidestatuslights")
                || name.equals("blockformplaneon")) {
            return AE2_BRIGHT_SCREEN_LEVEL;
        }
        if (name.startsWith("part")) {
            if (name.endsWith("_bright")) return AE2_BRIGHT_SCREEN_LEVEL;
            if (name.endsWith("_dark") || name.endsWith("_dark_locked")) return AE2_MEDIUM_SCREEN_LEVEL;
            if (name.endsWith("_colored") || name.endsWith("_colored_locked")) return AE2_COLORED_SCREEN_LEVEL;
        }
        if (name.startsWith("blockmechestitems_") || name.startsWith("blockmesecurityon_")
                || name.startsWith("blockcraftingmonitorfit_")) {
            if (name.endsWith("_light")) return AE2_BRIGHT_SCREEN_LEVEL;
            if (name.endsWith("_medium")) return AE2_MEDIUM_SCREEN_LEVEL;
            if (name.endsWith("_dark")) return AE2_COLORED_SCREEN_LEVEL;
        }
        return 0;
    }

    static EmissionMask emissionMask(ResourceLocation id, BufferedImage specular) {
        boolean emissionOnly = id.getResourceDomain().equals("appliedenergistics2")
                || (id.getResourceDomain().equals("minecraft") && id.getResourcePath().equals("glowstone"));
        return emissionMask(id, emissionOnly ? hasAuthoredEmission(specular) : specular != null);
    }

    static EmissionMask emissionMask(ResourceLocation id, boolean authoredEmission) {
        String domain = id.getResourceDomain(), path = id.getResourcePath();
        if (domain.equals("minecraft") && path.equals("glowstone")) {
            return authoredEmission ? EmissionMask.NONE : EmissionMask.GLOWSTONE;
        }
        if (isLitHeatingCoil(domain, path)) return EmissionMask.HEATING_COIL;
        if (isLitProjectRedLamp(id)) return EmissionMask.PROJECT_RED_LAMP;
        String name = path.toLowerCase(Locale.ROOT);
        if (domain.equals("chisel") && name.startsWith("antiblock/") && !name.startsWith("antiblock/black-")
                && (name.endsWith("-antiblock") || name.endsWith("-antiblock-ctm"))) return EmissionMask.ANTIBLOCK;
        if (authoredEmission) return EmissionMask.NONE;
        if (smartCableLayer(name) != 0 && name.charAt(13) != '0' && domain.equals("appliedenergistics2")) {
            return EmissionMask.AE2_CABLE;
        }
        if (isAe2WhiteMaskEmissive(domain, path)) return EmissionMask.AE2_CHANNEL;
        if (isAe2ColoredEmissive(domain, path)) return EmissionMask.AE2_SURFACE;
        if (!isMachineIndicator(domain, path)) return EmissionMask.NONE;
        return isAssemblerFront(domain, path) ? EmissionMask.ASSEMBLER : EmissionMask.INDICATOR;
    }

    private static boolean hasAuthoredEmission(BufferedImage image) {
        if (image == null) return false;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int alpha = image.getRGB(x, y) >>> 24;
                if (alpha > 0 && alpha < 255) return true;
            }
        }
        return false;
    }

    private static boolean isLitProjectRedLamp(ResourceLocation sprite) {
        return sprite.getResourcePath().startsWith("lighting/lampon/") && isProjectRedLamp(sprite);
    }

    private static boolean isProjectRedLamp(ResourceLocation sprite) {
        return sprite.getResourceDomain().equals("projectred") && PROJECT_RED_LAMP.matcher(sprite.getResourcePath()).matches();
    }

    static boolean isLitHeatingCoil(String domain, String path) {
        if (!domain.equals("gregtech")) return false;
        String name = path.toLowerCase(Locale.ROOT);
        // GregTech adds the foreground only for active coils. Its compact CTM uses tiles 10 and 11 for it.
        return (name.startsWith("iconsets/machine_coil_") && name.endsWith("_foreground"))
                || LIT_COIL_CTM.matcher(name).matches();
    }

    static int indicatorBrightness(int red, int green, int blue, int alpha) {
        int highest = Math.max(red, Math.max(green, blue));
        int lowest = Math.min(red, Math.min(green, blue));
        // GregTech glow layers include neutral screws and panel trim as well as the lamps.
        if (alpha < 26 || highest < 48 || highest - lowest < Math.max(24, highest / 4)) return 0;
        return Math.max(1, INDICATOR_STRENGTH * alpha / 255);
    }

    static boolean isAssemblerFront(String domain, String path) {
        return domain.equals("gregtech") && (path.equalsIgnoreCase("basicmachines/assembler/OVERLAY_FRONT_GLOW")
                || path.equalsIgnoreCase("basicmachines/assembler/OVERLAY_FRONT_ACTIVE_GLOW"));
    }

    static boolean isWhiteLamp(int red, int green, int blue, int alpha, int x, int y, int width, int height) {
        int column = x * 16 / width;
        int row = y * 16 / height;
        // The separate 3x4 white display on the assembler's authored glow sheet.
        return column >= 10 && column <= 12 && row >= 4 && row <= 7 && alpha >= 26
                && red >= 110 && Math.abs(red - green) <= 24 && Math.abs(red - blue) <= 24;
    }

    LampSprite lampSpriteAt(float u, float v) {
        float x = u * atlasWidth;
        float y = v * atlasHeight;
        var cell = lamps.get(tileKey((int) (x / ATLAS_CELL), (int) (y / ATLAS_CELL)));
        if (cell != null) {
            for (var sprite : cell) {
                if (x >= sprite.left() && x < sprite.right() && y >= sprite.top() && y < sprite.bottom()) {
                    return sprite;
                }
            }
        }
        return null;
    }

    private void indexLamps(TextureAtlasSprite sprite, List<IndicatorLamp> sources, EmissionMask mask) {
        int left = sprite.getOriginX(), top = sprite.getOriginY();
        int right = left + sprite.getIconWidth(), bottom = top + sprite.getIconHeight();
        var entry = new LampSprite(left, top, right, bottom, sources, mask);
        for (int y = top / ATLAS_CELL; y <= (bottom - 1) / ATLAS_CELL; y++) {
            for (int x = left / ATLAS_CELL; x <= (right - 1) / ATLAS_CELL; x++) {
                lamps.computeIfAbsent(tileKey(x, y), key -> new ArrayList<>()).add(entry);
            }
        }
    }

    static TerrainScene.Layer foliageLayer(String domain, String path) {
        String name = path.toLowerCase(Locale.ROOT);
        if (domain.equals("minecraft") && (name.equals("tallgrass") || name.equals("fern"))) {
            return TerrainScene.Layer.TALL_GRASS;
        }
        boolean leaves = switch (domain) {
            case "minecraft", "biomesoplenty" -> name.startsWith("leaves_");
            case "natura" -> name.contains("_leaves");
            case "forestry" -> name.startsWith("leaves/") && !name.startsWith("leaves/fruits.");
            default -> false;
        };
        return leaves ? TerrainScene.Layer.LEAVES : null;
    }

    private void indexFoliage(TextureAtlasSprite sprite, TerrainScene.Layer layer) {
        int left = sprite.getOriginX(), top = sprite.getOriginY();
        int right = left + sprite.getIconWidth(), bottom = top + sprite.getIconHeight();
        var entry = new FoliageSprite(left, top, right, bottom, layer);
        for (int y = top / ATLAS_CELL; y <= (bottom - 1) / ATLAS_CELL; y++) {
            for (int x = left / ATLAS_CELL; x <= (right - 1) / ATLAS_CELL; x++) {
                foliage.computeIfAbsent(tileKey(x, y), key -> new ArrayList<>()).add(entry);
            }
        }
    }

    TerrainScene.Layer foliageAt(float u, float v) {
        float x = u * atlasWidth;
        float y = v * atlasHeight;
        var cell = foliage.get(tileKey((int) (x / ATLAS_CELL), (int) (y / ATLAS_CELL)));
        if (cell != null) {
            for (var sprite : cell) {
                if (x >= sprite.left() && x < sprite.right() && y >= sprite.top() && y < sprite.bottom()) {
                    return sprite.layer();
                }
            }
        }
        return null;
    }

    private record FoliageSprite(int left, int top, int right, int bottom, TerrainScene.Layer layer) {}

    private void indexDecalSprite(TextureAtlasSprite sprite, ResourceLocation id, ByteBuffer albedo) {
        int x = sprite.getOriginX(), y = sprite.getOriginY();
        int right = x + sprite.getIconWidth(), bottom = y + sprite.getIconHeight();
        if (x < 0 || y < 0 || x >= right || y >= bottom || right > atlasWidth || bottom > atlasHeight) return;
        var kind = classifyDecalSprite(id.getResourceDomain(), id.getResourcePath(), sprite.hasAnimationMetadata(),
                albedo, atlasWidth, x, y, right, bottom);
        if (kind == DecalKind.NONE) return;
        boolean overlay = kind == DecalKind.OVERLAY;
        var entry = new DecalSprite(sprite, x, y, right, bottom, overlay);
        for (int row = y / ATLAS_CELL; row <= (bottom - 1) / ATLAS_CELL; row++) {
            for (int col = x / ATLAS_CELL; col <= (right - 1) / ATLAS_CELL; col++) {
                decalSprites.computeIfAbsent(tileKey(col, row), ignored -> new ArrayList<>()).add(entry);
            }
        }
        hasSpriteDecals |= overlay;
    }

    static DecalKind classifyDecalSprite(String domain, String path, boolean animated,
            ByteBuffer albedo, int atlasWidth, int left, int top, int right, int bottom) {
        if (left < 0 || top < 0 || left >= right || top >= bottom) return DecalKind.NONE;
        if (isGregTechOreOverlay(domain, path)) return DecalKind.OVERLAY;
        if (isGregTechHeatingCoil(domain, path)) return DecalKind.NONE;
        boolean explicitOverlay = isExplicitGregTechPanelOverlay(domain, path) || isAe2Overlay(domain, path);
        boolean gtPanelCandidate = explicitOverlay || isGregTechPanelCandidate(domain, path);
        if (!gtPanelCandidate && animated) return DecalKind.NONE;
        int opaqueFloor = gtPanelCandidate && !explicitOverlay ? GT_OPAQUE_BASE_MIN_ALPHA : 255;
        boolean hasTransparent = false;
        boolean hasVisible = false;
        for (int row = top; row < bottom; row++) {
            for (int col = left; col < right; col++) {
                int alpha = albedo.get((row * atlasWidth + col) * 4 + 3) & 255;
                if (alpha < opaqueFloor) {
                    hasTransparent = true;
                    if (!gtPanelCandidate) return DecalKind.NONE;
                }
                if (alpha > 1) hasVisible = true;
                if (hasTransparent && hasVisible) return DecalKind.OVERLAY;
            }
        }
        if (hasTransparent && animated && isMachineIndicator(domain, path)) return DecalKind.OVERLAY;
        if (explicitOverlay || animated || hasTransparent) return DecalKind.NONE;
        return DecalKind.OPAQUE_BASE;
    }

    static boolean isGregTechOreOverlay(String domain, String path) {
        if (!domain.equals("gregtech")) return false;
        String name = path.toLowerCase(Locale.ROOT);
        return name.startsWith("materialicons/")
                && (name.endsWith("/ore") || name.endsWith("/oresmall")
                    || name.endsWith("/ore_overlay") || name.endsWith("/oresmall_overlay"));
    }

    private static boolean isGregTechDomain(String domain) {
        return switch (domain) {
            case "gregtech", "miscutils", "ggfab", "tectech", "bartworks", "goodgenerator",
                    "gtnhlanth", "gtnhintergalactic", "kekztech", "kubatech" -> true;
            default -> false;
        };
    }

    private static boolean isGregTechHeatingCoil(String domain, String path) {
        if (isLitHeatingCoil(domain, path)) return true;
        if (!domain.equals("gregtech")) return false;
        String name = path.toLowerCase(Locale.ROOT);
        return name.startsWith("iconsets/machine_coil_");
    }

    private static boolean isExplicitGregTechPanelOverlay(String domain, String path) {
        if (!isGregTechDomain(domain)) return false;
        String name = path.toLowerCase(Locale.ROOT);
        if (BASIC_MACHINE_PANEL.matcher(name).matches()) return true;
        if (name.startsWith("iconsets/")) {
            String leaf = name.substring("iconsets/".length());
            return leaf.startsWith("overlay_") || leaf.contains("_overlay") || leaf.endsWith("_sign");
        }
        if (name.startsWith("tileentities/")) {
            String leaf = name.substring("tileentities/".length());
            return leaf.startsWith("overlay_") || leaf.contains("_overlay");
        }
        return false;
    }

    private static boolean isGregTechPanelCandidate(String domain, String path) {
        if (!isGregTechDomain(domain)) return false;
        String name = path.toLowerCase(Locale.ROOT);
        return name.startsWith("iconsets/") || name.startsWith("basicmachines/") || name.startsWith("tileentities/");
    }

    private static boolean isAe2Overlay(String domain, String path) {
        if (!domain.equals("appliedenergistics2")) return false;
        String name = path.toLowerCase(Locale.ROOT);
        if (isAe2ControllerLight(name) || isAe2ControllerConflict(name)) return true;
        return switch (name) {
            case "blockmolecularassemblerlights",
                    "blockioportsidelights", "blockioporttoplights", "blockioportsidestatus",
                    "blockspatialioportsidestatuslights", "blockinterfacestatuslights",
                    "blockqringcornerlight", "blockqringedgelight", "blockwirelesson",
                    "partmonitorsidesstatuslights", "partmonitorsidesstatus" -> true;
            default -> name.startsWith("blockmechestitems_")
                    || name.startsWith("blockmesecurityon_")
                    || name.startsWith("blockcraftingmonitorfit_");
        };
    }

    static Ae2Face ae2Face(String domain, String path, boolean authored) {
        if (!domain.equals("appliedenergistics2")) return null;
        String name = path.toLowerCase(Locale.ROOT);
        int cableLayer = smartCableLayer(name);
        if (cableLayer != 0) return new Ae2Face(false, 0, authored, Ae2FaceLighting.Power.SPRITE, cableLayer);
        if (isAe2ControllerPoweredBase(name)) {
            return new Ae2Face(false, 0, authored, Ae2FaceLighting.Power.CONTROLLER_BASE);
        }
        if (isAe2ControllerLight(name) || isAe2ControllerConflict(name)) {
            return new Ae2Face(false, 0, authored, Ae2FaceLighting.Power.CONTROLLER_OVERLAY);
        }
        if (name.equals("blockdrivefront")) {
            return new Ae2Face(false, 0, authored, Ae2FaceLighting.Power.DRIVE_CHASSIS);
        }
        if (name.equals("mestoragecelltextures")) {
            return new Ae2Face(false, 0, authored, Ae2FaceLighting.Power.DRIVE_SLOT);
        }
        int level = ae2TintedEmissionLevel(domain, name);
        // Cable-bus parts use their ItemPart sprite for the base front in the block atlas.
        boolean stack = name.startsWith("mesmart_") || name.startsWith("medense_")
                || name.startsWith("part") || name.startsWith("itempart.")
                || name.startsWith("blockspatialpylon") || name.startsWith("blockcrafting");
        if (name.equals("white")) return new Ae2Face(false, AE2_BRIGHT_SCREEN_LEVEL, authored, Ae2FaceLighting.Power.DRIVE);
        if (!stack && level == 0) return null;
        var power = Ae2FaceLighting.Power.SPRITE;
        if (level != 0 && name.startsWith("part")) {
            power = name.equals("partmonitorsidesstatuslights") ? Ae2FaceLighting.Power.DISPLAY_SIDE : Ae2FaceLighting.Power.DISPLAY;
        }
        return new Ae2Face(stack, level, authored, power);
    }

    private void indexAe2Sprite(TextureAtlasSprite sprite, Ae2Face face) {
        int left = sprite.getOriginX(), top = sprite.getOriginY();
        int right = left + sprite.getIconWidth(), bottom = top + sprite.getIconHeight();
        if (left < 0 || top < 0 || left >= right || top >= bottom || right > atlasWidth || bottom > atlasHeight) return;
        var entry = new Ae2Sprite(left, top, right, bottom, face);
        for (int row = top / ATLAS_CELL; row <= (bottom - 1) / ATLAS_CELL; row++) {
            for (int col = left / ATLAS_CELL; col <= (right - 1) / ATLAS_CELL; col++) {
                ae2Sprites.computeIfAbsent(tileKey(col, row), ignored -> new ArrayList<>()).add(entry);
            }
        }
    }

    boolean hasAe2Sprites() { return !ae2Sprites.isEmpty(); }

    Ae2Face ae2FaceAt(float u, float v) {
        float x = u * atlasWidth, y = v * atlasHeight;
        var cell = ae2Sprites.get(tileKey((int) (x / ATLAS_CELL), (int) (y / ATLAS_CELL)));
        if (cell == null) return null;
        for (var sprite : cell) {
            if (x >= sprite.left() && x < sprite.right() && y >= sprite.top() && y < sprite.bottom()) {
                return sprite.face();
            }
        }
        return null;
    }

    record Ae2Face(boolean stack, int level, boolean authored, Ae2FaceLighting.Power power, int cableLayer) {
        Ae2Face(boolean stack, int level, boolean authored, Ae2FaceLighting.Power power) {
            this(stack, level, authored, power, 0);
        }
    }
    private record Ae2Sprite(int left, int top, int right, int bottom, Ae2Face face) {}

    boolean hasSpriteDecals() { return hasSpriteDecals; }

    DecalSprite decalSpriteAt(float u, float v) {
        float x = u * atlasWidth, y = v * atlasHeight;
        var sprites = decalSprites.get(tileKey((int) (x / ATLAS_CELL), (int) (y / ATLAS_CELL)));
        if (sprites == null) return null;
        for (var sprite : sprites) {
            if (x >= sprite.left() && x < sprite.right() && y >= sprite.top() && y < sprite.bottom()) return sprite;
        }
        return null;
    }

    enum DecalKind { NONE, OPAQUE_BASE, OVERLAY }

    record DecalSprite(IIcon icon, int left, int top, int right, int bottom, boolean overlay) {}

    private List<IndicatorLamp> measureLamps(TextureAtlasSprite sprite, ByteBuffer albedo, BufferedImage indicatorImage,
            EmissionMask emission) {
        int left = Math.round(sprite.getMinU() * atlasWidth);
        int top = Math.round(sprite.getMinV() * atlasHeight);
        int width = Math.round(sprite.getMaxU() * atlasWidth) - left;
        int height = Math.round(sprite.getMaxV() * atlasHeight) - top;
        if (width <= 0 || height <= 0) return List.of();
        int[] colors = new int[256];
        byte[] mask = new byte[256];
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int sourceX = left + x * width / 16;
                int sourceY = top + y * height / 16;
                if (sourceX >= atlasWidth || sourceY >= atlasHeight) continue;
                int argb = indicatorImage != null
                        ? sample(indicatorImage, x, y, 16, 16) : atlasArgb(albedo, atlasWidth, sourceX, sourceY);
                int red = argb >>> 16 & 255, green = argb >>> 8 & 255, blue = argb & 255, alpha = argb >>> 24;
                int pixel = y * 16 + x;
                if (emission == EmissionMask.ASSEMBLER && isWhiteLamp(red, green, blue, alpha, x, y, 16, 16)) {
                    mask[pixel] = 2;
                } else if (emission.brightness(red, green, blue, alpha) != 0) {
                    mask[pixel] = 1;
                }
                colors[pixel] = red << 16 | green << 8 | blue;
            }
        }
        var sources = new ArrayList<IndicatorLamp>(2);
        int[] queue = new int[256];
        for (int seed = 0; seed < mask.length; seed++) {
            byte kind = mask[seed];
            if (kind == 0) continue;
            var lamp = new LampPixels();
            int size = enqueue(mask, queue, 0, seed, kind);
            for (int head = 0; head < size; head++) {
                int pixel = queue[head];
                int x = pixel & 15, y = pixel >>> 4;
                lamp.add(x, y, colors[pixel]);
                if (x > 0) size = enqueue(mask, queue, size, pixel - 1, kind);
                if (x < 15) size = enqueue(mask, queue, size, pixel + 1, kind);
                if (y > 0) size = enqueue(mask, queue, size, pixel - 16, kind);
                if (y < 15) size = enqueue(mask, queue, size, pixel + 16, kind);
            }
            if (lamp.count >= 2) sources.add(toLamp(lamp, sprite, emission == EmissionMask.HEATING_COIL ? 18f : 54f));
        }
        return sources;
    }

    private static int enqueue(byte[] mask, int[] queue, int size, int pixel, byte kind) {
        if (mask[pixel] != kind) return size;
        mask[pixel] = 0;
        queue[size] = pixel;
        return size + 1;
    }

    private static IndicatorLamp toLamp(LampPixels lamp, TextureAtlasSprite sprite, float radiance) {
        int lampWidth = lamp.right - lamp.left + 1;
        int lampHeight = lamp.bottom - lamp.top + 1;
        float scale = radiance / (lampWidth * lampHeight);
        float u = sprite.getMinU(), v = sprite.getMinV();
        float du = sprite.getMaxU() - u, dv = sprite.getMaxV() - v;
        return new IndicatorLamp(u + du * (lamp.left + 0.5f * lampWidth) / 16f,
                v + dv * (lamp.top + 0.5f * lampHeight) / 16f,
                du * lampWidth / 16f, dv * lampHeight / 16f,
                scale * lamp.red, scale * lamp.green, scale * lamp.blue);
    }

    record IndicatorLamp(float u, float v, float width, float height, float red, float green, float blue) {}
    record LampSprite(int left, int top, int right, int bottom, List<IndicatorLamp> lamps, EmissionMask mask) {
        boolean heatingCoil() { return mask == EmissionMask.HEATING_COIL; }
    }

    private static final class LampPixels {
        private int count;
        private int left = 15, top = 15, right, bottom;
        private float red, green, blue;

        private void add(int x, int y, int rgb) {
            left = Math.min(left, x);
            top = Math.min(top, y);
            right = Math.max(right, x);
            bottom = Math.max(bottom, y);
            red += linear(rgb >>> 16 & 255);
            green += linear(rgb >>> 8 & 255);
            blue += linear(rgb & 255);
            count++;
        }
    }

    private static float linear(int channel) {
        float srgb = channel / 255f;
        return srgb <= 0.04045f ? srgb / 12.92f : (float) Math.pow((srgb + 0.055f) / 1.055f, 2.4);
    }

    static boolean shouldReadNormal(boolean loadAuthoredPbr, GlassFinish finish) {
        return loadAuthoredPbr || finish != null;
    }

    static boolean shouldReadSpecular(boolean loadAuthoredPbr, String domain) {
        return loadAuthoredPbr || "appliedenergistics2".equals(domain);
    }

    static byte authoredMetallic(int argb) {
        return (byte) (((argb >>> 8) & 255) >= 230 ? 255 : 0);
    }

    private static int sample(BufferedImage image, int x, int y, int width, int height) {
        return sampleSidecar(image, x, y, width, height, 1);
    }

    static int sampleSidecar(BufferedImage image, int x, int y, int width, int height, int frameCount) {
        int imageWidth = image.getWidth();
        int imageHeight = image.getHeight();
        if (frameCount > 1 && imageHeight % frameCount == 0 && imageHeight / frameCount == imageWidth) {
            imageHeight = imageWidth;
        }
        return image.getRGB(x * imageWidth / width, y * imageHeight / height);
    }

    private static int atlasArgb(ByteBuffer albedo, int stride, int x, int y) {
        int offset = (y * stride + x) * 4;
        return Byte.toUnsignedInt(albedo.get(offset + 3)) << 24 | Byte.toUnsignedInt(albedo.get(offset)) << 16
                | Byte.toUnsignedInt(albedo.get(offset + 1)) << 8 | Byte.toUnsignedInt(albedo.get(offset + 2));
    }

    private static byte emissionChannel(int input, int brightness) {
        return LINEAR_EMISSION_TO_SRGB[(brightness << 8) | input];
    }

    private static byte emissionChannel(int input, int brightness, EmissionMask mask) {
        byte encoded = emissionChannel(input, brightness);
        // The shared legacy atlas has hardware sRGB decoding. Preserve the input
        // expected by the native emissive shader for these masks.
        return (mask == EmissionMask.GLOWSTONE || mask == EmissionMask.AE2_CABLE)
                ? SRGB_ATLAS_INPUT[Byte.toUnsignedInt(encoded)] : encoded;
    }

    enum EmissionMask {
        NONE, INDICATOR, ASSEMBLER, HEATING_COIL, ANTIBLOCK, PROJECT_RED_LAMP, AE2_SURFACE, AE2_CHANNEL, AE2_CABLE, GLOWSTONE;

        boolean isLampSurface() {
            return this == ANTIBLOCK || this == PROJECT_RED_LAMP || this == AE2_SURFACE
                    || this == AE2_CHANNEL || this == AE2_CABLE || this == GLOWSTONE;
        }

        int brightness(int red, int green, int blue, int alpha) {
            if (this == NONE) return 0;
            if (this == INDICATOR || this == ASSEMBLER) return indicatorBrightness(red, green, blue, alpha);
            if (alpha < 26 || (red | green | blue) == 0) return 0;
            if (this == AE2_CABLE) {
                return Math.max(Math.max(red, green), blue) >= 128 ? AE2_CABLE_STRENGTH * alpha / 255 : 0;
            }
            if (this == AE2_SURFACE) {
                int highest = Math.max(red, Math.max(green, blue));
                int lowest = Math.min(red, Math.min(green, blue));
                if (highest < 48 || highest - lowest < Math.max(24, highest / 4)) return 0;
                return Math.max(1, AE2_SURFACE_STRENGTH * alpha / 255);
            }
            if (this == AE2_CHANNEL) {
                int highest = Math.max(red, Math.max(green, blue));
                int lowest = Math.min(red, Math.min(green, blue));
                // Lit smart-cable channel bars and IO port / wireless LEDs are bright white or saturated, while unlit bars are black.
                if (highest < 128 && (highest < 48 || highest - lowest < Math.max(24, highest / 4))) return 0;
                return Math.max(1, AE2_CHANNEL_STRENGTH * alpha / 255);
            }
            int strength = switch (this) {
                case HEATING_COIL -> COIL_STRENGTH;
                case ANTIBLOCK -> ANTIBLOCK_STRENGTH;
                case PROJECT_RED_LAMP -> PROJECT_RED_LAMP_STRENGTH;
                case GLOWSTONE -> GLOWSTONE_STONE_STRENGTH + (GLOWSTONE_STRENGTH - GLOWSTONE_STONE_STRENGTH)
                        * Math.max(0, Math.max(red, Math.max(green, blue)) - GLOWSTONE_STONE_PEAK)
                        / (255 - GLOWSTONE_STONE_PEAK);
                default -> 0;
            };
            return strength * alpha / 255;
        }

        int brightnessAt(int red, int green, int blue, int alpha, int x, int y, int width, int height) {
            if (this == PROJECT_RED_LAMP) {
                // The one-texel bezel is opaque on both stock lamp textures.
                int column = x * 16 / width;
                int row = y * 16 / height;
                if (row == 0 || row == 15 || column == 0 || column == 15) return 0;
            }
            return brightness(red, green, blue, alpha);
        }
    }

    static void writeAnimatedIndicator(ByteBuffer output, int argb, EmissionMask mask) {
        writeAnimatedIndicator(output, argb, mask, 0, 0, 1, 1);
    }

    static void writeAnimatedIndicator(ByteBuffer output, int argb, EmissionMask mask,
            int x, int y, int width, int height) {
        int red = argb >>> 16 & 255;
        int green = argb >>> 8 & 255;
        int blue = argb & 255;
        int brightness = mask.brightnessAt(red, green, blue, argb >>> 24, x, y, width, height);
        output.put(emissionChannel(red, brightness, mask)).put(emissionChannel(green, brightness, mask))
                .put(emissionChannel(blue, brightness, mask)).put(brightness == 0 ? (byte) 0 : (byte) 255);
    }

    static long tileKey(int x, int y) { return (long) x << 32 | (y & 0xffffffffL); }

    Map<Long, IndicatorTile> animatedIndicators() { return animatedIndicators; }

    record IndicatorTile(int x, int y, int width, int height, int sourceWidth, int sourceHeight, EmissionMask mask) {
        private static IndicatorTile of(TextureAtlasSprite sprite, int atlasWidth, int atlasHeight, int width, int height,
                EmissionMask mask) {
            int sourceX = sprite.getOriginX();
            int sourceY = sprite.getOriginY();
            int left = sourceX * width / atlasWidth;
            int top = sourceY * height / atlasHeight;
            int right = Math.min(atlasWidth, sourceX + sprite.getIconWidth()) * width / atlasWidth;
            int bottom = Math.min(atlasHeight, sourceY + sprite.getIconHeight()) * height / atlasHeight;
            return new IndicatorTile(left, top, right - left, bottom - top, sprite.getIconWidth(), sprite.getIconHeight(), mask);
        }
    }

    private static SurfaceRelief fallback(ResourceLocation sprite) {
        String path = sprite.getResourcePath().toLowerCase(Locale.ROOT);
        if (path.contains("leaves")) return SurfaceRelief.LEAVES;
        return switch (sprite.getResourceDomain()) {
            case "minecraft" -> {
                if (path.startsWith("planks_") || path.startsWith("log_")) yield SurfaceRelief.WOOD;
                if (path.equals("grass_top") || path.equals("grass_side_overlay")) yield SurfaceRelief.GRASS;
                if (path.equals("dirt") || path.equals("grass_side") || path.equals("gravel")
                        || path.equals("sand") || path.equals("red_sand")) yield SurfaceRelief.EARTH;
                if (path.startsWith("quartz_block")) yield SurfaceRelief.POLISHED_STONE;
                if (path.equals("stone") || path.equals("cobblestone") || path.startsWith("stonebrick")
                        || path.startsWith("nether_brick") || path.equals("brick")) {
                    yield SurfaceRelief.STONE;
                }
                yield null;
            }
            case "gregtech" -> path.startsWith("iconsets/")
                    && (path.startsWith("iconsets/machine_") || path.contains("casing"))
                    && !path.contains("overlay") && !path.endsWith("_glow") && !path.contains("glass")
                    ? SurfaceRelief.MACHINE : null;
            case "projectred" -> PROJECT_RED_LAMP.matcher(path).matches() ? SurfaceRelief.LAMP_COVER : null;
            case "appliedenergistics2" -> switch (path) {
                case "blockcontroller", "blockcontrollercolumn", "blockdrive", "blockdrivebottom", "blockdrivefront",
                        "blockdriveside", "blockenergycell" -> SurfaceRelief.MACHINE;
                default -> null;
            };
            default -> null;
        };
    }

    static int padTransparentLeafColors(ByteBuffer albedo, int stride, int left, int top, int right, int bottom) {
        long red = 0, green = 0, blue = 0;
        int opaque = 0;
        for (int y = top; y < bottom; y++) for (int x = left; x < right; x++) {
            int pixel = 4 * (y * stride + x);
            if (Byte.toUnsignedInt(albedo.get(pixel + 3)) < 128) continue;
            red += Byte.toUnsignedInt(albedo.get(pixel));
            green += Byte.toUnsignedInt(albedo.get(pixel + 1));
            blue += Byte.toUnsignedInt(albedo.get(pixel + 2));
            opaque++;
        }
        if (opaque == 0) return 0;
        // Leave a darker shade between leaves when this sprite is drawn as solid at a distance.
        byte r = (byte) Math.round(0.78 * red / opaque);
        byte g = (byte) Math.round(0.78 * green / opaque);
        byte b = (byte) Math.round(0.78 * blue / opaque);
        int filled = 0;
        for (int y = top; y < bottom; y++) for (int x = left; x < right; x++) {
            int pixel = 4 * (y * stride + x);
            if (albedo.getInt(pixel) != 0) continue;
            albedo.put(pixel, r).put(pixel + 1, g).put(pixel + 2, b);
            filled++;
        }
        return filled;
    }

    private static BufferedImage read(Minecraft game, ResourceLocation sprite, String suffix) {
        var resource = new ResourceLocation(sprite.getResourceDomain(), "textures/blocks/" + sprite.getResourcePath() + suffix + ".png");
        try (var stream = game.getResourceManager().getResource(resource).getInputStream()) {
            var image = ImageIO.read(stream);
            if (image != null) return image;
        } catch (IOException ignored) {
            // Sidecars are optional.
        }
        return null;
    }

    private long upload(ByteBuffer pixels, int width, int height, long hash, int format, int purpose) {
        return textures.createFromMemory(TextureFromMemoryInfo.builder().hash(hash).size(width, height)
                .format(format).purpose(purpose).pixelData(pixels).build());
    }

    private static byte[] emissionSamples() {
        byte[] samples = new byte[255 * 256];
        for (int channel = 0; channel < 256; channel++) {
            double linear = linear(channel);
            for (int brightness = 1; brightness < 255; brightness++) {
                double radiant = linear * brightness / 254.0;
                double encoded = BlockLightColor.encodeSrgb(radiant);
                samples[(brightness << 8) | channel] = (byte) Math.round(255.0 * encoded);
            }
        }
        return samples;
    }

    long normal() { return normal; }
    long roughness() { return roughness; }
    long metallic() { return metallic; }
    long emission() { return emission; }

    @Override
    public void close() {
        animatedIndicators.clear();
        lamps.clear();
        foliage.clear();
        decalSprites.clear();
        ae2Sprites.clear();
        hasSpriteDecals = false;
        lightColors.clear();
        SceneCleanup.runAll(
                () -> { if (emission != 0) { textures.destroy(emission); emission = 0; } },
                () -> { if (normal != 0) { textures.destroy(normal); normal = 0; } },
                () -> { if (roughness != 0) { textures.destroy(roughness); roughness = 0; } },
                () -> { if (metallic != 0) { textures.destroy(metallic); metallic = 0; } });
    }

    @Lwjgl3Aware
    private static final class Channels implements AutoCloseable {
        private final int width;
        private final int height;
        private ByteBuffer normal;
        private ByteBuffer roughness;
        private ByteBuffer metallic;
        private ByteBuffer emission;

        private Channels(int width, int height) {
            this.width = width;
            this.height = height;
        }

        int blit(TextureAtlasSprite sprite, int atlasWidth, int atlasHeight, BufferedImage n, BufferedImage s, boolean writeAuthoredSpecular,
                ByteBuffer albedo, SurfaceRelief relief, GlassFinish glassNormal, EmissionMask mask,
                BufferedImage indicatorImage) {
            boolean indicator = mask != EmissionMask.NONE;
            int frameCount = Math.max(1, sprite.getFrameCount());
            // Minecraft can add eight texels around each sprite for anisotropic filtering.
            int originX = Math.round(sprite.getMinU() * atlasWidth);
            int originY = Math.round(sprite.getMinV() * atlasHeight);
            int endX = Math.min(atlasWidth, Math.round(sprite.getMaxU() * atlasWidth));
            int endY = Math.min(atlasHeight, Math.round(sprite.getMaxV() * atlasHeight));
            int left = originX * width / atlasWidth;
            int top = originY * height / atlasHeight;
            int right = endX * width / atlasWidth;
            int bottom = endY * height / atlasHeight;
            if (left < 0 || top < 0 || right <= left || bottom <= top) return 0;
            int paddedLeafPixels = relief == SurfaceRelief.LEAVES && frameCount <= 1
                    ? padTransparentLeafColors(albedo, atlasWidth, originX, originY, endX, endY) : 0;
            if ((n != null || relief != null || glassNormal != null) && normal == null) {
                normal = MemoryUtil.memAlloc(width * height * 4);
                for (int pixel = 0; pixel < width * height; pixel++) {
                    normal.putInt(0xffff8080);
                }
                normal.flip();
            }
            if ((s != null && writeAuthoredSpecular || relief != null) && roughness == null) {
                roughness = MemoryUtil.memAlloc(width * height);
                metallic = MemoryUtil.memCalloc(width * height);
                MemoryUtil.memSet(roughness, 230);
            }
            if (indicator && emission == null) emission = MemoryUtil.memCalloc(width * height * 4);
            for (int y = top; y < bottom; y++) {
                for (int x = left; x < right; x++) {
                    int offset = y * width + x;
                    int brightness = 0;
                    if (n != null) {
                        int argb = sampleSidecar(n, x - left, y - top, right - left, bottom - top, frameCount);
                        SurfaceRelief.writeAuthoredNormal(normal, offset * 4, argb);
                    } else if (glassNormal != null) {
                        int sourceX = Math.max(originX, x * atlasWidth / width);
                        int sourceY = Math.max(originY, y * atlasHeight / height);
                        if (glassNormal.usesTextureHeight()) {
                            glassNormal.writeTexturedNormal(normal, offset * 4, albedo, atlasWidth,
                                    sourceX, sourceY, originX, originY, endX, endY);
                        } else {
                            int alpha = atlasArgb(albedo, atlasWidth, sourceX, sourceY) >>> 24;
                            int dx = 0, dy = 0;
                            if (glassNormal == GlassFinish.PATTERNED) {
                                dx = (atlasArgb(albedo, atlasWidth, Math.min(endX - 1, sourceX + 1), sourceY) >>> 24)
                                        - (atlasArgb(albedo, atlasWidth, Math.max(originX, sourceX - 1), sourceY) >>> 24);
                                dy = (atlasArgb(albedo, atlasWidth, sourceX, Math.min(endY - 1, sourceY + 1)) >>> 24)
                                        - (atlasArgb(albedo, atlasWidth, sourceX, Math.max(originY, sourceY - 1)) >>> 24);
                            }
                            glassNormal.writeNormal(normal, offset * 4, sourceX - originX, sourceY - originY, alpha, dx, dy);
                        }
                    } else if (relief != null) {
                        int sourceX = Math.max(originX, x * atlasWidth / width);
                        int sourceY = Math.max(originY, y * atlasHeight / height);
                        relief.writeNormal(normal, offset * 4, albedo, atlasWidth,
                                sourceX, sourceY, originX, originY, endX, endY);
                    }
                    if (s != null) {
                        int argb = sampleSidecar(s, x - left, y - top, right - left, bottom - top, frameCount);
                        if (writeAuthoredSpecular) {
                            roughness.put(offset, SurfaceRelief.authoredRoughness(argb));
                            metallic.put(offset, authoredMetallic(argb));
                        }
                        brightness = argb >>> 24;
                    } else if (relief != null) {
                        roughness.put(offset, (byte) Math.round(relief.roughness() * 255f));
                    }
                    if ((brightness > 0 && brightness < 255) || indicator) {
                        int sourceX = Math.max(originX, x * atlasWidth / width);
                        int sourceY = Math.max(originY, y * atlasHeight / height);
                        int argb = indicatorImage != null ? sample(indicatorImage, x - left, y - top, right - left, bottom - top)
                                : atlasArgb(albedo, atlasWidth, sourceX, sourceY);
                        int red = argb >>> 16 & 255, green = argb >>> 8 & 255, blue = argb & 255;
                        int alpha = argb >>> 24;
                        if (mask.isLampSurface()) {
                            int surfaceStrength = mask.brightnessAt(red, green, blue, alpha, sourceX - originX,
                                    sourceY - originY, endX - originX, endY - originY);
                            if (surfaceStrength == 0) continue;
                            if (brightness == 0 || brightness == 255) brightness = surfaceStrength;
                        } else if (indicator && (brightness == 0 || brightness == 255)) {
                            brightness = mask == EmissionMask.ASSEMBLER && isWhiteLamp(red, green, blue, alpha, sourceX - originX,
                                    sourceY - originY, endX - originX, endY - originY)
                                    ? INDICATOR_STRENGTH : mask.brightness(red, green, blue, alpha);
                        }
                        if (brightness == 0) continue;
                        if (emission == null) emission = MemoryUtil.memCalloc(width * height * 4);
                        int target = offset * 4;
                        // Scale light in linear space then encode it in the emission texture's sRGB format.
                        emission.put(target, emissionChannel(red, brightness, mask));
                        emission.put(target + 1, emissionChannel(green, brightness, mask));
                        emission.put(target + 2, emissionChannel(blue, brightness, mask));
                        emission.put(target + 3, (byte) 255);
                    }
                }
            }
            return paddedLeafPixels;
        }

        @Override
        public void close() {
            MemoryUtil.memFree(normal);
            MemoryUtil.memFree(roughness);
            MemoryUtil.memFree(metallic);
            MemoryUtil.memFree(emission);
        }
    }
}
