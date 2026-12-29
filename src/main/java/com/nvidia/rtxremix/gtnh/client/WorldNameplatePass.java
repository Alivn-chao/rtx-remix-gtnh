package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.GlyphPageMirror;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.mixin.FontRendererAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.entity.Entity;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.lwjgl.opengl.GL45C.*;

/**
 * Captures 1.7.10 entity and player nameplates ({@code Render.func_147906_a})
 * and submits them natively into RTX under {@link InstanceCategoryBit#WORLD_UI},
 * mirroring Minecraft font glyph pages through {@link GlyphPageMirror}.
 */
@Lwjgl3Aware
final class WorldNameplatePass implements AutoCloseable {
    private static final float NAMEPLATE_SCALE = 0.016666668F * 1.6F;
    private static final float BACKPLATE_OFFSET = 0.0025F;
    private static final float TEXT_EMISSIVE_INTENSITY = 0.45F;
    private static final int BACKPLATE_COLOR = 0x73000000; // ~45% alpha black
    private static final int MAX_GLYPH_PAGES = 32;
    private static final int MAX_FONT_TEXTURE_BYTES = 16 * 1024 * 1024;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x1000L);

    /** Vanilla 1.7.10 default font (ascii.png) character mapping table (indices 0..255). */
    static final String DEFAULT_FONT_CHARS =
            "\u00c0\u00c1\u00c2\u00c8\u00ca\u00cb\u00cd\u00d3\u00d4\u00d5\u00da\u00df\u00e3\u00f5\u011f\u0130"
          + "\u0131\u0152\u0153\u015e\u015f\u0174\u0175\u017e\u0207\u0000\u0000\u0000\u0000\u0000\u0000\u0000"
          + " !\"#$%&'()*+,-./0123456789:;<=>?"
          + "@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\]^_"
          + "`abcdefghijklmnopqrstuvwxyz{|}~\u0000"
          + "\u00c7\u00fc\u00e9\u00e2\u00e4\u00e0\u00e5\u00e7\u00ea\u00eb\u00e8\u00ef\u00ee\u00ec\u00c4\u00c5"
          + "\u00c9\u00e6\u00c6\u00f4\u00f6\u00f2\u00fb\u00f9\u00ff\u00d6\u00dc\u00f8\u00a3\u00d8\u00d7\u0192"
          + "\u00e1\u00ed\u00f3\u00fa\u00f1\u00d1\u00aa\u00ba\u00bf\u00ae\u00ac\u00bd\u00bc\u00a1\u00ab\u00bb"
          + "\u2591\u2592\u2593\u2502\u2524\u2561\u2562\u2556\u2555\u2563\u2551\u2557\u255d\u255c\u255b\u2510"
          + "\u2514\u2534\u252c\u251c\u2500\u253c\u255e\u255f\u255a\u2554\u2569\u2566\u2560\u2550\u256c\u2567"
          + "\u2568\u2564\u2565\u2559\u2558\u2552\u2553\u256b\u256a\u2518\u250c\u2588\u2584\u258c\u2590\u2580"
          + "\u03b1\u03b2\u0393\u03c0\u03a3\u03c3\u03bc\u03c4\u03a6\u0398\u03a9\u03b4\u221e\u2205\u2208\u2229"
          + "\u2261\u00b1\u2265\u2264\u2320\u2321\u00f7\u2248\u00b0\u2219\u00b7\u221a\u207f\u00b2\u25a0\u0000";

    private static final String FORMAT_CODES = "0123456789abcdefklmnor";

    private final MeshUploader uploader;
    private final RendererScene scene;
    private final Transform transform = new Transform();
    private final Map<ResourceLocation, MirroredFontPage> fontPages = new HashMap<>();
    private final List<Quad> backplateQuads = new ArrayList<>();
    private final Map<ResourceLocation, List<Quad>> glyphQuadsByPage = new HashMap<>();
    private final Map<ResourceLocation, List<Quad>> signGlyphQuadsByPage = new HashMap<>();
    private final List<Mesh> activeMeshes = new ArrayList<>();

    private Material backplateMaterial;
    private InstanceInfoBlendEXT textBlend;
    private long textBlendPtr;
    private int captureOriginX;
    private int captureOriginZ;
    private int pendingNameplates;
    private int lastSubmittedNameplates;
    private int pendingSigns;
    private int lastSubmittedSigns;

    WorldNameplatePass(MeshUploader uploader, RendererScene scene) {
        this.uploader = uploader;
        this.scene = scene;
    }

    void beginFrame() {
        pendingNameplates = 0;
        pendingSigns = 0;
        backplateQuads.clear();
        for (var list : glyphQuadsByPage.values()) list.clear();
        for (var list : signGlyphQuadsByPage.values()) list.clear();
    }

    boolean capture(RenderManager renderManager, FontRenderer fontRenderer, Entity entity,
            String label, double relX, double relY, double relZ, int maxDistance, SceneCamera camera) {
        if (renderManager == null || fontRenderer == null || entity == null || label == null || label.isEmpty()) {
            return false;
        }
        if (renderManager.livingPlayer == null) return false;
        double distSq = entity.getDistanceSqToEntity(renderManager.livingPlayer);
        if (distSq > (double) maxDistance * maxDistance) return true; // Out of range; suppress no-op host call.

        var accessor = (FontRendererAccessor) fontRenderer;
        int[] charWidth = accessor.remixGtnh$charWidth();
        byte[] glyphWidth = accessor.remixGtnh$glyphWidth();
        int[] colorCode = accessor.remixGtnh$colorCode();
        ResourceLocation defaultFont = accessor.remixGtnh$locationFontTexture();
        if (charWidth == null || glyphWidth == null || colorCode == null || defaultFont == null) return false;

        int originX = camera.originX();
        int originZ = camera.originZ();
        if (pendingNameplates == 0 && pendingSigns == 0) {
            captureOriginX = originX;
            captureOriginZ = originZ;
        }
        double anchorX = RenderManager.renderPosX + relX - captureOriginX;
        double anchorY = RenderManager.renderPosY + relY + entity.height + 0.5;
        double anchorZ = RenderManager.renderPosZ + relZ - captureOriginZ;

        double yawRad = Math.toRadians(-renderManager.playerViewY);
        double pitchRad = Math.toRadians(renderManager.playerViewX);
        double cy = Math.cos(yawRad);
        double sy = Math.sin(yawRad);
        double cp = Math.cos(pitchRad);
        double sp = Math.sin(pitchRad);

        // Local +X -> screen right, local +Y -> screen down, normal -> toward camera.
        double rightX = -cy * NAMEPLATE_SCALE;
        double rightY = 0.0;
        double rightZ = sy * NAMEPLATE_SCALE;

        double downX = -sy * sp * NAMEPLATE_SCALE;
        double downY = -cp * NAMEPLATE_SCALE;
        double downZ = -cy * sp * NAMEPLATE_SCALE;

        float nx = (float) (-sy * cp);
        float ny = (float) sp;
        float nz = (float) (-cy * cp);

        boolean sneaking = entity.isSneaking();
        int yOffset = "deadmau5".equals(label) ? -10 : 0;
        float textWidth = measureFormattedWidth(label, accessor.remixGtnh$unicodeFlag(), charWidth, glyphWidth);
        if (!(textWidth > 0.0f)) return false;

        // Verify all needed font pages can be mirrored before mutating buffers.
        int halfW = (int) (textWidth * 0.5f);
        float startX = -halfW;
        double plateAnchorX = anchorX - nx * BACKPLATE_OFFSET;
        double plateAnchorY = anchorY - ny * BACKPLATE_OFFSET;
        double plateAnchorZ = anchorZ - nz * BACKPLATE_OFFSET;

        int plateColor = sneaking ? 0x40000000 : BACKPLATE_COLOR;
        var tempGlyphs = new ArrayList<PageGlyph>(label.length());
        float cursorX = startX;
        int currentRgb = 0xFFFFFF;
        int alpha = sneaking ? 0x66 : 0xFF;
        boolean bold = false;
        boolean italic = false;
        boolean unicodeMode = accessor.remixGtnh$unicodeFlag();

        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c == '\u00a7' && i + 1 < label.length()) {
                int fmt = FORMAT_CODES.indexOf(Character.toLowerCase(label.charAt(i + 1)));
                if (fmt >= 0 && fmt < 16) {
                    bold = false;
                    italic = false;
                    currentRgb = colorCode[fmt];
                } else if (fmt == 17) {
                    bold = true;
                } else if (fmt == 20) {
                    italic = true;
                } else if (fmt == 21) {
                    bold = false;
                    italic = false;
                    currentRgb = 0xFFFFFF;
                }
                i++;
                continue;
            }
            if (c == ' ') {
                cursorX += 4.0f;
                if (bold) cursorX += 1.0f;
                continue;
            }
            int defaultIdx = unicodeMode ? -1 : DEFAULT_FONT_CHARS.indexOf(c);
            int abgr = toAbgr(currentRgb, alpha);
            if (defaultIdx >= 0 && defaultIdx < charWidth.length) {
                MirroredFontPage page = ensureFontPage(defaultFont);
                if (page == null) return false;
                float u0 = ((defaultIdx & 15) * 8) / 128.0f;
                float v0 = ((defaultIdx >> 4) * 8) / 128.0f;
                float glyphW = charWidth[defaultIdx] - 0.01f;
                float u1 = (((defaultIdx & 15) * 8) + glyphW - 1.0f) / 128.0f;
                float v1 = (((defaultIdx >> 4) * 8) + 7.99f) / 128.0f;
                float shear = italic ? 1.0f : 0.0f;
                float drawW = glyphW - 1.0f;
                addBillboardGlyph(tempGlyphs, defaultFont, anchorX, anchorY, anchorZ,
                        rightX, rightY, rightZ, downX, downY, downZ, nx, ny, nz,
                        cursorX, yOffset, drawW, 7.99f, shear, u0, v0, u1, v1, abgr);
                if (bold) {
                    addBillboardGlyph(tempGlyphs, defaultFont, anchorX, anchorY, anchorZ,
                            rightX, rightY, rightZ, downX, downY, downZ, nx, ny, nz,
                            cursorX + 1.0f, yOffset, drawW, 7.99f, shear, u0, v0, u1, v1, abgr);
                }
                cursorX += charWidth[defaultIdx] + (bold ? 1.0f : 0.0f);
            } else {
                int gw = glyphWidth[c] & 0xFF;
                if (gw == 0) continue;
                int pageNum = c >> 8;
                ResourceLocation unicodePage = accessor.remixGtnh$getUnicodePageLocation(pageNum);
                MirroredFontPage page = ensureFontPage(unicodePage);
                if (page == null) return false;
                int startCol = gw >>> 4;
                int endCol = (gw & 15) + 1;
                float pxU = ((c & 15) * 16) + startCol;
                float pxV = ((c & 255) >> 4) * 16;
                float span = (endCol - startCol) - 0.02f;
                float u0 = pxU / 256.0f;
                float v0 = pxV / 256.0f;
                float u1 = (pxU + span) / 256.0f;
                float v1 = (pxV + 15.98f) / 256.0f;
                float shear = italic ? 1.0f : 0.0f;
                float drawW = span * 0.5f;
                addBillboardGlyph(tempGlyphs, unicodePage, anchorX, anchorY, anchorZ,
                        rightX, rightY, rightZ, downX, downY, downZ, nx, ny, nz,
                        cursorX, yOffset, drawW, 7.99f, shear, u0, v0, u1, v1, abgr);
                if (bold) {
                    addBillboardGlyph(tempGlyphs, unicodePage, anchorX, anchorY, anchorZ,
                            rightX, rightY, rightZ, downX, downY, downZ, nx, ny, nz,
                            cursorX + 0.5f, yOffset, drawW, 7.99f, shear, u0, v0, u1, v1, abgr);
                }
                cursorX += (endCol - startCol) * 0.5f + 1.0f + (bold ? 0.5f : 0.0f);
            }
        }

        // Emit backing rectangle + glyphs
        backplateQuads.add(makeBillboardQuad(plateAnchorX, plateAnchorY, plateAnchorZ,
                rightX, rightY, rightZ, downX, downY, downZ, nx, ny, nz,
                -halfW - 1.0f, -1.0f + yOffset, halfW + 1.0f, 8.0f + yOffset,
                0.0f, 0.0f, 0.0f, 0.0f, 0.0f, plateColor));
        for (var pg : tempGlyphs) {
            glyphQuadsByPage.computeIfAbsent(pg.page, k -> new ArrayList<>()).add(pg.quad);
        }
        pendingNameplates++;
        return true;
    }

    /**
     * Captures vanilla 1.7.10 {@link TileEntitySign} text into native RTX world geometry
     * (with exact standing/wall placement) so sign text remains crisp under Angelica's
     * shader-based BatchingFontRenderer and visible in reflections.
     */
    boolean captureSignText(FontRenderer fontRenderer, TileEntitySign sign,
            double relX, double relY, double relZ, SceneCamera camera) {
        if (fontRenderer == null || sign == null || sign.signText == null || sign.signText.length == 0) return false;
        boolean anyLine = false;
        for (String s : sign.signText) {
            if (s != null && !s.isEmpty()) { anyLine = true; break; }
        }
        if (!anyLine) return false;

        var accessor = (FontRendererAccessor) fontRenderer;
        int[] charWidth = accessor.remixGtnh$charWidth();
        byte[] glyphWidth = accessor.remixGtnh$glyphWidth();
        int[] colorCode = accessor.remixGtnh$colorCode();
        ResourceLocation defaultFont = accessor.remixGtnh$locationFontTexture();
        if (charWidth == null || glyphWidth == null || colorCode == null || defaultFont == null) return false;

        int originX = camera.originX();
        int originZ = camera.originZ();
        if (pendingNameplates == 0 && pendingSigns == 0) {
            captureOriginX = originX;
            captureOriginZ = originZ;
        }

        final float boardScale = 0.6666667f;
        final float textScale = 0.016666668f * boardScale;
        boolean standing = sign.getBlockType() == Blocks.standing_sign;
        int meta = sign.getBlockMetadata();
        float angleDeg;
        if (standing) {
            angleDeg = (meta * 360) / 16.0f;
        } else {
            angleDeg = switch (meta) {
                case 2 -> 180.0f;
                case 4 -> 90.0f;
                case 5 -> -90.0f;
                default -> 0.0f;
            };
        }
        double rad = Math.toRadians(-angleDeg);
        double cos = Math.cos(rad);
        double sin = Math.sin(rad);

        // Local axes after glRotatef(-angleDeg, 0, 1, 0):
        // +X (right) = (cos, 0, -sin), +Y (up) = (0, 1, 0), +Z (front normal) = (sin, 0, cos).
        double localOffsetZ = (standing ? 0.0 : -0.4375) + 0.072 * boardScale;
        double localOffsetY = (standing ? 0.0 : -0.3125) + 0.5 * boardScale;
        double anchorX = RenderManager.renderPosX + relX + 0.5 + sin * localOffsetZ - captureOriginX;
        double anchorY = RenderManager.renderPosY + relY + 0.75 * boardScale + localOffsetY;
        double anchorZ = RenderManager.renderPosZ + relZ + 0.5 + cos * localOffsetZ - captureOriginZ;

        double rightX = cos * textScale;
        double rightY = 0.0;
        double rightZ = -sin * textScale;
        double downX = 0.0;
        double downY = -textScale;
        double downZ = 0.0;
        float nx = (float) sin;
        float ny = 0.0f;
        float nz = (float) cos;

        boolean unicodeMode = accessor.remixGtnh$unicodeFlag();
        var tempGlyphs = new ArrayList<PageGlyph>(32);
        int lineCount = sign.signText.length;
        for (int lineIdx = 0; lineIdx < lineCount; lineIdx++) {
            String rawLine = sign.signText[lineIdx];
            if (rawLine == null || rawLine.isEmpty()) continue;
            if (lineIdx == sign.lineBeingEdited) rawLine = "> " + rawLine + " <";
            float lineWidth = measureFormattedWidth(rawLine, unicodeMode, charWidth, glyphWidth);
            if (!(lineWidth > 0.0f)) continue;

            float cursorX = -lineWidth * 0.5f;
            float lineY = lineIdx * 10.0f - lineCount * 5.0f;
            int currentRgb = 0x101010;
            boolean bold = false;
            boolean italic = false;
            for (int i = 0; i < rawLine.length(); i++) {
                char c = rawLine.charAt(i);
                if (c == '\u00a7' && i + 1 < rawLine.length()) {
                    int fmt = FORMAT_CODES.indexOf(Character.toLowerCase(rawLine.charAt(i + 1)));
                    if (fmt >= 0 && fmt < 16) {
                        bold = false;
                        italic = false;
                        currentRgb = colorCode[fmt];
                    } else if (fmt == 17) {
                        bold = true;
                    } else if (fmt == 20) {
                        italic = true;
                    } else if (fmt == 21) {
                        bold = false;
                        italic = false;
                        currentRgb = 0x101010;
                    }
                    i++;
                    continue;
                }
                if (c == ' ') {
                    cursorX += 4.0f + (bold ? 1.0f : 0.0f);
                    continue;
                }
                int defaultIdx = unicodeMode ? -1 : DEFAULT_FONT_CHARS.indexOf(c);
                int abgr = toAbgr(currentRgb, 0xFF);
                if (defaultIdx >= 0 && defaultIdx < charWidth.length) {
                    MirroredFontPage page = ensureFontPage(defaultFont);
                    if (page == null) return false;
                    float u0 = ((defaultIdx & 15) * 8) / 128.0f;
                    float v0 = ((defaultIdx >> 4) * 8) / 128.0f;
                    float glyphW = charWidth[defaultIdx] - 0.01f;
                    float u1 = (((defaultIdx & 15) * 8) + glyphW - 1.0f) / 128.0f;
                    float v1 = (((defaultIdx >> 4) * 8) + 7.99f) / 128.0f;
                    float shear = italic ? 1.0f : 0.0f;
                    float drawW = glyphW - 1.0f;
                    addBillboardGlyph(tempGlyphs, defaultFont, anchorX, anchorY, anchorZ,
                            rightX, rightY, rightZ, downX, downY, downZ, nx, ny, nz,
                            cursorX, lineY, drawW, 7.99f, shear, u0, v0, u1, v1, abgr);
                    if (bold) {
                        addBillboardGlyph(tempGlyphs, defaultFont, anchorX, anchorY, anchorZ,
                                rightX, rightY, rightZ, downX, downY, downZ, nx, ny, nz,
                                cursorX + 1.0f, lineY, drawW, 7.99f, shear, u0, v0, u1, v1, abgr);
                    }
                    cursorX += charWidth[defaultIdx] + (bold ? 1.0f : 0.0f);
                } else {
                    int gw = glyphWidth[c] & 0xFF;
                    if (gw == 0) continue;
                    int pageNum = c >> 8;
                    ResourceLocation unicodePage = accessor.remixGtnh$getUnicodePageLocation(pageNum);
                    MirroredFontPage page = ensureFontPage(unicodePage);
                    if (page == null) return false;
                    int startCol = gw >>> 4;
                    int endCol = (gw & 15) + 1;
                    float pxU = ((c & 15) * 16) + startCol;
                    float pxV = ((c & 255) >> 4) * 16;
                    float span = (endCol - startCol) - 0.02f;
                    float u0 = pxU / 256.0f;
                    float v0 = pxV / 256.0f;
                    float u1 = (pxU + span) / 256.0f;
                    float v1 = (pxV + 15.98f) / 256.0f;
                    float shear = italic ? 1.0f : 0.0f;
                    float drawW = span * 0.5f;
                    addBillboardGlyph(tempGlyphs, unicodePage, anchorX, anchorY, anchorZ,
                            rightX, rightY, rightZ, downX, downY, downZ, nx, ny, nz,
                            cursorX, lineY, drawW, 7.99f, shear, u0, v0, u1, v1, abgr);
                    if (bold) {
                        addBillboardGlyph(tempGlyphs, unicodePage, anchorX, anchorY, anchorZ,
                                rightX, rightY, rightZ, downX, downY, downZ, nx, ny, nz,
                                cursorX + 0.5f, lineY, drawW, 7.99f, shear, u0, v0, u1, v1, abgr);
                    }
                    cursorX += (endCol - startCol) * 0.5f + 1.0f + (bold ? 0.5f : 0.0f);
                }
            }
        }
        if (tempGlyphs.isEmpty()) return false;
        for (var pg : tempGlyphs) {
            signGlyphQuadsByPage.computeIfAbsent(pg.page, k -> new ArrayList<>()).add(pg.quad);
        }
        pendingSigns++;
        return true;
    }

    static float measureFormattedWidth(String label, boolean unicodeMode, int[] charWidth, byte[] glyphWidth) {
        float width = 0.0f;
        boolean bold = false;
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c == '\u00a7' && i + 1 < label.length()) {
                int fmt = FORMAT_CODES.indexOf(Character.toLowerCase(label.charAt(i + 1)));
                if (fmt >= 0 && fmt < 16) bold = false;
                else if (fmt == 17) bold = true;
                else if (fmt == 21) bold = false;
                i++;
                continue;
            }
            if (c == ' ') {
                width += 4.0f + (bold ? 1.0f : 0.0f);
                continue;
            }
            int idx = unicodeMode ? -1 : DEFAULT_FONT_CHARS.indexOf(c);
            if (idx >= 0 && idx < charWidth.length) {
                width += charWidth[idx] + (bold ? 1.0f : 0.0f);
            } else {
                int gw = glyphWidth[c] & 0xFF;
                if (gw != 0) {
                    int startCol = gw >>> 4;
                    int endCol = (gw & 15) + 1;
                    width += (endCol - startCol) * 0.5f + 1.0f + (bold ? 0.5f : 0.0f);
                }
            }
        }
        return width;
    }

    static int toAbgr(int rgb, int alpha) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return ((alpha & 0xFF) << 24) | (b << 16) | (g << 8) | r;
    }

    int publish(int originX, int originZ) {
        lastSubmittedNameplates = 0;
        lastSubmittedSigns = 0;
        int count = pendingNameplates;
        int signCount = pendingSigns;
        pendingNameplates = 0;
        pendingSigns = 0;
        retireMeshes();
        if (count <= 0 && signCount <= 0) return 0;

        ensureBlend();
        transform.setIdentity();
        transform.matrix[3] = captureOriginX - originX;
        transform.matrix[11] = captureOriginZ - originZ;

        if (!backplateQuads.isEmpty()) {
            Material plateMat = getOrCreateBackplateMaterial();
            submitQuadBatch(backplateQuads, plateMat, 0L, InstanceCategoryBit.WORLD_UI);
            backplateQuads.clear();
        }
        for (var entry : glyphQuadsByPage.entrySet()) {
            var quads = entry.getValue();
            if (quads.isEmpty()) continue;
            var page = fontPages.get(entry.getKey());
            if (page != null && page.material != null) {
                submitQuadBatch(quads, page.material, textBlendPtr, InstanceCategoryBit.WORLD_UI);
            }
            quads.clear();
        }
        for (var entry : signGlyphQuadsByPage.entrySet()) {
            var quads = entry.getValue();
            if (quads.isEmpty()) continue;
            var page = fontPages.get(entry.getKey());
            if (page != null && page.material != null) {
                submitQuadBatch(quads, page.material, textBlendPtr, 0);
            }
            quads.clear();
        }
        lastSubmittedNameplates = count;
        lastSubmittedSigns = signCount;
        return count + signCount;
    }

    int lastSubmittedNameplates() { return lastSubmittedNameplates; }
    int lastSubmittedSigns() { return lastSubmittedSigns; }

    void clearWorld() {
        beginFrame();
        lastSubmittedNameplates = 0;
        lastSubmittedSigns = 0;
        retireMeshes();
    }

    void releaseTextures() {
        clearWorld();
        for (var page : fontPages.values()) {
            if (page.material != null) page.material.close();
            if (page.textureHandle != 0L) scene.textures().destroy(page.textureHandle);
        }
        fontPages.clear();
        if (backplateMaterial != null) {
            backplateMaterial.close();
            backplateMaterial = null;
        }
    }

    @Override
    public void close() {
        releaseTextures();
        if (textBlend != null) {
            textBlend.freeNative();
            textBlend = null;
            textBlendPtr = 0L;
        }
    }

    private void submitQuadBatch(List<Quad> quads, Material material, long blendPtr, int categoryBit) {
        int vertexCount = quads.size() * 4;
        var source = new MeshUploader.Source(vertexCount, false, MeshUploader.Topology.QUADS, output -> {
            for (int i = 0, n = quads.size(); i < n; i++) {
                quads.get(i).writeTo(output);
            }
            output.flip();
            return new MeshUploader.WrittenSurface(vertexCount, material);
        });
        Mesh mesh = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
        mesh.drawDoubleSided(transform, categoryBit, blendPtr);
        activeMeshes.add(mesh);
    }

    private MirroredFontPage ensureFontPage(ResourceLocation loc) {
        if (loc == null) return null;
        MirroredFontPage existing = fontPages.get(loc);
        if (existing != null) return existing;
        if (fontPages.size() >= MAX_GLYPH_PAGES) return null;

        var texManager = Minecraft.getMinecraft().getTextureManager();
        ITextureObject texObj = texManager.getTexture(loc);
        if (texObj == null) {
            int prev = glGetInteger(GL_TEXTURE_BINDING_2D);
            texManager.bindTexture(loc);
            texObj = texManager.getTexture(loc);
            glBindTexture(GL_TEXTURE_2D, prev);
            if (texObj == null) return null;
        }
        int glTex = texObj.getGlTextureId();
        if (glTex <= 0 || !glIsTexture(glTex)) return null;
        int w = glGetTextureLevelParameteri(glTex, 0, GL_TEXTURE_WIDTH);
        int h = glGetTextureLevelParameteri(glTex, 0, GL_TEXTURE_HEIGHT);
        if (w <= 0 || h <= 0 || (long) w * h * 4L > MAX_FONT_TEXTURE_BYTES) return null;

        ByteBuffer pixels = MemoryUtil.memAlloc(w * h * 4);
        try {
            readTextureRgba(glTex, pixels);
            var mirror = new GlyphPageMirror(w, h, false);
            mirror.replaceRgba(pixels);
            ByteBuffer upload = MemoryUtil.memAlloc(mirror.data().length);
            long texHandle = 0L;
            try {
                upload.put(mirror.data()).flip();
                texHandle = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                        .hash(NEXT_HASH.getAndIncrement())
                        .size(w, h)
                        .format(TextureFormat.RGBA8_UNORM)
                        .purpose(TexturePurpose.COLOR)
                        .pixelData(upload)
                        .build());
            } finally {
                MemoryUtil.memFree(upload);
            }
            var opaque = MaterialInfoOpaqueEXT.builder()
                    .roughnessConstant(1.0f)
                    .metallicConstant(0.0f)
                    .useDrawCallAlphaState(true)
                    .blendEnabled(true)
                    .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                    .build();
            Material mat = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(texHandle)
                    .emissiveTexture(texHandle)
                    .emissiveIntensity(TEXT_EMISSIVE_INTENSITY)
                    .filterMode(0)
                    .opaqueExt(opaque)
                    .build());
            var page = new MirroredFontPage(mirror, texHandle, mat);
            fontPages.put(loc, page);
            return page;
        } catch (RuntimeException | LinkageError error) {
            return null;
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    private static void readTextureRgba(int glTex, ByteBuffer pixels) {
        try (var stack = MemoryStack.stackPush()) {
            int pbo = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
            var packState = stack.ints(GL_PACK_ALIGNMENT, GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS, GL_PACK_SKIP_PIXELS);
            var saved = stack.mallocInt(packState.capacity());
            for (int i = 0; i < packState.capacity(); i++) saved.put(i, glGetInteger(packState.get(i)));
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            try {
                glPixelStorei(GL_PACK_ALIGNMENT, 1);
                for (int i = 1; i < packState.capacity(); i++) glPixelStorei(packState.get(i), 0);
                glGetTextureImage(glTex, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            } finally {
                for (int i = 0; i < packState.capacity(); i++) glPixelStorei(packState.get(i), saved.get(i));
                glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
            }
        }
    }

    private Material getOrCreateBackplateMaterial() {
        if (backplateMaterial != null) return backplateMaterial;
        var opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(0.0f, 0.0f, 0.0f)
                .opacityConstant(0.45f)
                .roughnessConstant(1.0f)
                .metallicConstant(0.0f)
                .useDrawCallAlphaState(false)
                .blendEnabled(true)
                .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                .build();
        backplateMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                .hash(NEXT_HASH.getAndIncrement())
                .opaqueExt(opaque)
                .build());
        return backplateMaterial;
    }

    private void ensureBlend() {
        if (textBlend != null) return;
        textBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(1);
        textBlendPtr = textBlend.allocNative(0L);
        if (textBlendPtr == 0L) {
            textBlend.freeNative();
            textBlend = null;
            throw new IllegalStateException("Unable to allocate nameplate blend state");
        }
    }

    private void retireMeshes() {
        for (int i = 0, n = activeMeshes.size(); i < n; i++) activeMeshes.get(i).retire();
        activeMeshes.clear();
    }

    private static void addBillboardGlyph(List<PageGlyph> out, ResourceLocation page,
            double ax, double ay, double az,
            double rx, double ry, double rz,
            double dx, double dy, double dz,
            float nx, float ny, float nz,
            float x0, float y0, float w, float h, float shear,
            float u0, float v0, float u1, float v1, int abgr) {
        out.add(new PageGlyph(page, makeBillboardQuad(ax, ay, az, rx, ry, rz, dx, dy, dz,
                nx, ny, nz, x0, y0, x0 + w, y0 + h, shear, u0, v0, u1, v1, abgr)));
    }

    private static Quad makeBillboardQuad(double ax, double ay, double az,
            double rx, double ry, double rz,
            double dx, double dy, double dz,
            float nx, float ny, float nz,
            float lx0, float ly0, float lx1, float ly1, float shear,
            float u0, float v0, float u1, float v1, int abgr) {
        // v0 = top-left (+shear), v1 = bottom-left (-shear), v2 = bottom-right (-shear), v3 = top-right (+shear)
        float p0x = (float) (ax + (lx0 + shear) * rx + ly0 * dx);
        float p0y = (float) (ay + (lx0 + shear) * ry + ly0 * dy);
        float p0z = (float) (az + (lx0 + shear) * rz + ly0 * dz);

        float p1x = (float) (ax + (lx0 - shear) * rx + ly1 * dx);
        float p1y = (float) (ay + (lx0 - shear) * ry + ly1 * dy);
        float p1z = (float) (az + (lx0 - shear) * rz + ly1 * dz);

        float p2x = (float) (ax + (lx1 - shear) * rx + ly1 * dx);
        float p2y = (float) (ay + (lx1 - shear) * ry + ly1 * dy);
        float p2z = (float) (az + (lx1 - shear) * rz + ly1 * dz);

        float p3x = (float) (ax + (lx1 + shear) * rx + ly0 * dx);
        float p3y = (float) (ay + (lx1 + shear) * ry + ly0 * dy);
        float p3z = (float) (az + (lx1 + shear) * rz + ly0 * dz);

        return new Quad(p0x, p0y, p0z, u0, v0,
                p1x, p1y, p1z, u0, v1,
                p2x, p2y, p2z, u1, v1,
                p3x, p3y, p3z, u1, v0,
                nx, ny, nz, abgr);
    }

    private record MirroredFontPage(GlyphPageMirror mirror, long textureHandle, Material material) {}
    private record PageGlyph(ResourceLocation page, Quad quad) {}

    private record Quad(
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3,
            float nx, float ny, float nz, int abgr) {
        void writeTo(ByteBuffer out) {
            putVertex(out, x0, y0, z0, u0, v0);
            putVertex(out, x1, y1, z1, u1, v1);
            putVertex(out, x2, y2, z2, u2, v2);
            putVertex(out, x3, y3, z3, u3, v3);
        }

        private void putVertex(ByteBuffer out, float x, float y, float z, float u, float v) {
            int pos = out.position();
            out.putFloat(pos, x);
            out.putFloat(pos + 4, y);
            out.putFloat(pos + 8, z);
            out.putFloat(pos + 12, nx);
            out.putFloat(pos + 16, ny);
            out.putFloat(pos + 20, nz);
            out.putFloat(pos + 24, u);
            out.putFloat(pos + 28, v);
            out.putInt(pos + 32, abgr);
            out.putInt(pos + 36, 0);
            out.putInt(pos + 40, 0);
            out.putInt(pos + 44, 0);
            out.putInt(pos + 48, 0);
            out.putInt(pos + 52, 0);
            out.putInt(pos + 56, 0);
            out.putInt(pos + 60, 0);
            out.position(pos + HardcodedVertex.STRIDE);
        }
    }
}
