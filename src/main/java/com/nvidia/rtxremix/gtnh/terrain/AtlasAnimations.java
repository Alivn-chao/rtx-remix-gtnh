package com.nvidia.rtxremix.gtnh.terrain;

import com.gtnewhorizons.angelica.glsm.GLSMQueries;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.core.AutoPbrClassifier;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.mixin.TextureAtlasSpriteAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.data.AnimationMetadataSection;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteOrder;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntFunction;

import static org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D;
import static org.lwjgl.opengl.GL11C.glGetInteger;

/** One queue per host atlas. Copy animation uploads before the tick's CPU buffers can be reused. */
@Lwjgl3Aware
public final class AtlasAnimations {
    private static final int CELL = 32;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MIN_SCRATCH_BYTES = 16 * 1024;
    private final Consumer<TexturePatchInfo> uploader;
    private final IntFunction<ByteBuffer> allocator;
    private final Consumer<ByteBuffer> freer;
    private final Map<Long, Region> pending = new LinkedHashMap<>();
    private final HashMap<Long, TileFingerprint> lastUploaded = new HashMap<>();
    final AtlasCellUsage usage = new AtlasCellUsage();
    private ByteBuffer pixelScratch;
    private ByteBuffer indicatorScratch;
    private ByteBuffer pbrScratch;
    private long texture;
    private int albedoFormat;
    private long emission;
    private long normal;
    private long roughness;
    private long metallic;
    private long heightTex;
    private long sssThickness;
    private VendingPanel vendingPanel;
    private Map<Long, AtlasMaterials.IndicatorTile> indicators = Map.of();
    private Map<Long, AtlasMaterials.AnimatedPbrTile> animatedPbr = Map.of();
    private Map<Long, AtlasMaterials.AnimatedAutoPbrTile> animatedAutoPbr = Map.of();
    private Map<Long, TextureAtlasSprite> itemSprites;
    private Thread renderThread;
    private int atlas;
    private int width;
    private int height;
    private int targetWidth;
    private int targetHeight;
    private int columns;
    private int pendingBytes;
    private long updates;
    private long pbrUpdates;
    private long skippedDuplicateUpdates;
    private long bindGeneration;
    private boolean failed;

    public AtlasAnimations(RemixAPI api) {
        this(api::updateTextureFromMemory, MemoryUtil::memAlloc, MemoryUtil::memFree);
    }

    AtlasAnimations(Consumer<TexturePatchInfo> uploader, IntFunction<ByteBuffer> allocator, Consumer<ByteBuffer> freer) {
        this.uploader = uploader;
        this.allocator = allocator;
        this.freer = freer;
    }

    void bind(int atlas, long texture, int width, int height, int albedoFormat, AtlasMaterials materials) {
        bind(atlas, texture, width, height, width, height, albedoFormat, materials);
    }

    /** Item draws have no terrain section mask. Accept only exact uploads to stitched animated sprites. */
    public void bindItems(int atlas, long texture, int width, int height, int albedoFormat,
            AtlasMaterials materials, Iterable<TextureAtlasSprite> sprites) {
        bind(atlas, texture, width, height, albedoFormat, materials);
        itemSprites = new HashMap<>();
        for (var sprite : sprites) {
            if (sprite == null || sprite.getFrameCount() <= 1) continue;
            itemSprites.put(AtlasMaterials.centerKey(sprite.getOriginX(), sprite.getOriginY(),
                    sprite.getIconWidth(), sprite.getIconHeight()), sprite);
        }
    }

    void bind(int atlas, long texture, int width, int height, int targetWidth, int targetHeight,
            int albedoFormat, AtlasMaterials materials) {
        invalidate();
        this.atlas = atlas;
        this.texture = texture;
        this.albedoFormat = albedoFormat;
        emission = materials == null ? 0L : materials.emission();
        normal = materials == null ? 0L : materials.normal();
        roughness = materials == null ? 0L : materials.roughness();
        metallic = materials == null ? 0L : materials.metallic();
        heightTex = materials == null ? 0L : materials.height();
        sssThickness = materials == null ? 0L : materials.sssThickness();
        vendingPanel = materials == null ? null : materials.vendingPanel();
        indicators = materials == null ? Map.of() : materials.animatedIndicators();
        animatedPbr = materials == null ? Map.of() : materials.animatedPbrTiles();
        animatedAutoPbr = materials == null ? Map.of() : materials.animatedAutoPbrTiles();
        this.width = width;
        this.height = height;
        this.targetWidth = targetWidth;
        this.targetHeight = targetHeight;
        columns = (width + CELL - 1) / CELL;
        renderThread = Thread.currentThread();
        failed = false;
    }

    public void record(int[] argb, int width, int height, int x, int y) {
        if (!accepts(argb, width, height, x, y)) return;
        int bound = RemixClient.angelicaLoaded()
                ? GLSMQueries.glGetInteger(GL_TEXTURE_BINDING_2D)
                : glGetInteger(GL_TEXTURE_BINDING_2D);
        if (bound != atlas) return;
        recordValidated(argb, width, height, x, y, width * height);
    }

    void recordChecked(int[] argb, int width, int height, int x, int y) {
        if (accepts(argb, width, height, x, y)) recordValidated(argb, width, height, x, y, width * height);
    }

    /**
     * Returns the symmetric Angelica {@code SpritePadding} gutter width if {@code (uploadX, uploadY, uploadWidth, uploadHeight)}
     * matches either the unpadded sprite rectangle or a symmetrically padded upload around it, or {@code -1} otherwise.
     */
    static int resolvePadding(int uploadX, int uploadY, int uploadWidth, int uploadHeight,
            int spriteX, int spriteY, int spriteWidth, int spriteHeight) {
        int pad = spriteX - uploadX;
        if (pad < 0 || pad != spriteY - uploadY) return -1;
        if (uploadWidth != spriteWidth + 2 * pad || uploadHeight != spriteHeight + 2 * pad) return -1;
        // Angelica SpritePadding uses gutter 0, 1 (mip 0 block atlas), or 1 << mipLevel (up to 64).
        if (pad != 0 && (pad > 64 || (pad & (pad - 1)) != 0)) return -1;
        return pad;
    }

    static int[] extractInnerArgb(int[] argb, int uploadWidth, int spriteWidth, int spriteHeight, int pad) {
        if (pad == 0) return argb;
        int[] inner = new int[spriteWidth * spriteHeight];
        for (int row = 0; row < spriteHeight; row++) {
            System.arraycopy(argb, (row + pad) * uploadWidth + pad, inner, row * spriteWidth, spriteWidth);
        }
        return inner;
    }

    private boolean accepts(int[] argb, int width, int height, int x, int y) {
        if (Thread.currentThread() != renderThread || texture == 0 || failed || argb == null
                || width <= 0 || height <= 0 || x < 0 || y < 0
                || x > this.width - width || y > this.height - height) return false;
        long pixels = (long) width * height;
        if (pixels > argb.length || pixels > MAX_BYTES / Integer.BYTES) return false;
        if (itemSprites == null) return containsUsedCell(x, y, width, height);
        var sprite = itemSprites.get(AtlasMaterials.centerKey(x, y, width, height));
        return sprite != null && resolvePadding(x, y, width, height,
                sprite.getOriginX(), sprite.getOriginY(), sprite.getIconWidth(), sprite.getIconHeight()) >= 0;
    }

    private void recordValidated(int[] argb, int width, int height, int x, int y, int pixels) {
        long key = AtlasMaterials.centerKey(x, y, width, height);
        // Identical color frames may still change gloss or normals. Snapshot the host sequence at upload,
        // since Angelica may advance its counter without uploading another frame before flush.
        var pbr = animatedPbr.get(key);
        boolean matchedPbr = pbr != null && resolvePadding(x, y, width, height,
                pbr.sourceX(), pbr.sourceY(), pbr.sourceWidth(), pbr.sourceHeight()) >= 0;
        var sampling = matchedPbr ? resolveSpriteFrameSampling(pbr.sprite(), pbr.frameCount()) : null;
        var fingerprint = fingerprint(argb, width, height, pixels, sampling);
        Region previous = pending.get(key);
        int previousBytes = previous == null ? 0 : previous.argb().length * Integer.BYTES;
        if (fingerprint.equals(lastUploaded.get(key))) {
            if (previous != null) {
                pending.remove(key);
                pendingBytes -= previousBytes;
            }
            skippedDuplicateUpdates++;
            return;
        }
        if (previous != null && fingerprint.equals(previous.fingerprint())) {
            skippedDuplicateUpdates++;
            return;
        }
        int bytes = pixels * Integer.BYTES;
        if (pendingBytes - previousBytes + bytes > MAX_BYTES) return;
        pending.put(key, new Region(x, y, width, height, Arrays.copyOf(argb, pixels), fingerprint, bindGeneration));
        pendingBytes += bytes - previousBytes;
    }

    private static TileFingerprint fingerprint(int[] argb, int width, int height, int pixels, FrameSampling sampling) {
        long h1 = 0xcbf29ce484222325L ^ (((long) width << 32) | (height & 0xffffffffL));
        long h2 = 0x9e3779b97f4a7c15L ^ pixels;
        for (int i = 0; i < pixels; i++) {
            long v = argb[i] & 0xffffffffL;
            h1 = (h1 ^ v) * 0x100000001b3L;
            h2 = Long.rotateLeft(h2 ^ (v * 0x9e3779b97f4a7c15L), 27) + 0x94d049bb133111ebL;
        }
        return new TileFingerprint(width, height, h1, h2, sampling);
    }

    void collectCells(ByteBuffer vertices, int count, BitSet cells, boolean tiled) {
        int last = -1;
        for (int vertex = 0; vertex < count; vertex++) {
            int offset = vertex * HardcodedVertex.STRIDE;
            // Extended UVs can point into a different sprite. Only static quads were
            // extended, so they never need a patch from the animation uploader.
            if (tiled && (vertex & 3) == 0 && vertices.getInt(offset + 40) != 0) {
                vertex += 3;
                continue;
            }
            float u = vertices.getFloat(offset + 24);
            float v = vertices.getFloat(offset + 28);
            if (u >= 0 && u <= 1 && v >= 0 && v <= 1) {
                int x = Math.min(width - 1, (int) (u * width)) / CELL;
                int y = Math.min(height - 1, (int) (v * height)) / CELL;
                int cell = y * columns + x;
                if (cell != last) cells.set(cell);
                last = cell;
            }
        }
    }

    private boolean containsUsedCell(int x, int y, int width, int height) {
        int lastColumn = (x + width - 1) / CELL;
        int lastRow = (y + height - 1) / CELL;
        for (int row = y / CELL; row <= lastRow; row++) {
            int first = row * columns;
            if (usage.intersects(first + x / CELL, first + lastColumn)) return true;
        }
        return false;
    }

    private ByteBuffer ensureScratch(ByteBuffer current, int required) {
        if (current != null && current.capacity() >= required) {
            current.clear();
            return current;
        }
        if (current != null) freer.accept(current);
        return allocator.apply(Math.max(required, MIN_SCRATCH_BYTES));
    }

    public void flush() {
        if (pending.isEmpty()) return;
        if (texture == 0 || failed) {
            pending.clear();
            pendingBytes = 0;
            return;
        }
        long flushGeneration = bindGeneration;
        pending.values().removeIf(region -> region.generation() != flushGeneration);
        if (pending.isEmpty()) {
            pendingBytes = 0;
            return;
        }
        try {
            int totalPixelBytes = 0;
            int totalIndicatorBytes = 0;
            int totalPbrBytes = 0;
            for (var item : pending.entrySet()) {
                var region = item.getValue();
                int dstX = (int) ((long) region.x() * targetWidth / width);
                int dstY = (int) ((long) region.y() * targetHeight / height);
                int dstWidth = targetWidth == width ? region.width()
                        : Math.max(1, (int) ((long) (region.x() + region.width()) * targetWidth / width) - dstX);
                int dstHeight = targetHeight == height ? region.height()
                        : Math.max(1, (int) ((long) (region.y() + region.height()) * targetHeight / height) - dstY);
                totalPixelBytes += dstWidth * dstHeight * Integer.BYTES;
                var indicator = emission == 0 ? null : indicators.get(item.getKey());
                boolean hasIndicator = indicator != null && resolvePadding(region.x(), region.y(),
                        region.width(), region.height(), indicator.sourceX(), indicator.sourceY(),
                        indicator.sourceWidth(), indicator.sourceHeight()) >= 0;
                if (hasIndicator) {
                    totalIndicatorBytes += indicator.width() * indicator.height() * Integer.BYTES;
                }
                var pbr = animatedPbr.get(item.getKey());
                boolean pbrNorm = false, pbrMat = false;
                if (pbr != null && resolvePadding(region.x(), region.y(), region.width(), region.height(),
                        pbr.sourceX(), pbr.sourceY(), pbr.sourceWidth(), pbr.sourceHeight()) >= 0) {
                    int pbrPixels = pbr.pbrWidth() * pbr.pbrHeight();
                    if (normal != 0L && pbr.normalOthFrames() != null) { totalPbrBytes += pbrPixels * 2; pbrNorm = true; }
                    if (roughness != 0L && pbr.roughnessFrames() != null) { totalPbrBytes += pbrPixels; pbrMat = true; }
                    if (metallic != 0L && pbr.metallicFrames() != null) totalPbrBytes += pbrPixels;
                    if (heightTex != 0L && pbr.heightFrames() != null) totalPbrBytes += pbrPixels;
                    if (sssThickness != 0L && pbr.sssFrames() != null) totalPbrBytes += pbrPixels * 4;
                    if (!hasIndicator && emission != 0L && pbr.emissiveAlphaFrames() != null) {
                        totalIndicatorBytes += pbr.emWidth() * pbr.emHeight() * Integer.BYTES;
                    }
                }
                var autoTile = animatedAutoPbr.get(item.getKey());
                if (autoTile != null && resolvePadding(region.x(), region.y(), region.width(), region.height(),
                        autoTile.sourceX(), autoTile.sourceY(), autoTile.sourceWidth(), autoTile.sourceHeight()) >= 0) {
                    int pbrPixels = autoTile.pbrWidth() * autoTile.pbrHeight();
                    if (!pbrNorm && normal != 0L && autoTile.writeNormal()) totalPbrBytes += pbrPixels * 2;
                    if (!pbrMat && autoTile.writeMaterial()) {
                        if (roughness != 0L) totalPbrBytes += pbrPixels;
                        if (metallic != 0L) totalPbrBytes += pbrPixels;
                    }
                }
            }
            pixelScratch = ensureScratch(pixelScratch, totalPixelBytes);
            if (totalIndicatorBytes > 0) indicatorScratch = ensureScratch(indicatorScratch, totalIndicatorBytes);
            if (totalPbrBytes > 0) pbrScratch = ensureScratch(pbrScratch, totalPbrBytes);

            var patches = new ArrayList<TexturePatch>(pending.size());
            var emissivePatches = new ArrayList<TexturePatch>();
            var normalPatches = new ArrayList<TexturePatch>();
            var roughnessPatches = new ArrayList<TexturePatch>();
            var metallicPatches = new ArrayList<TexturePatch>();
            var heightPatches = new ArrayList<TexturePatch>();
            var sssPatches = new ArrayList<TexturePatch>();
            int offset = 0;
            int emissionOffset = 0;
            int pbrOffset = 0;
            for (var item : pending.entrySet()) {
                var region = item.getValue();
                int dstX = (int) ((long) region.x() * targetWidth / width);
                int dstY = (int) ((long) region.y() * targetHeight / height);
                int dstWidth = targetWidth == width ? region.width()
                        : Math.max(1, (int) ((long) (region.x() + region.width()) * targetWidth / width) - dstX);
                int dstHeight = targetHeight == height ? region.height()
                        : Math.max(1, (int) ((long) (region.y() + region.height()) * targetHeight / height) - dstY);
                int bytes = dstWidth * dstHeight * Integer.BYTES;
                var patch = new TexturePatch();
                patch.dstX = dstX;
                patch.dstY = dstY;
                patch.width = dstWidth;
                patch.height = dstHeight;
                patch.format = albedoFormat;
                patch.rowPitch = dstWidth * Integer.BYTES;
                patch.pixelData = pixelScratch.slice(offset, bytes).order(ByteOrder.LITTLE_ENDIAN);
                var pbr = animatedPbr.get(item.getKey());
                int pbrPad = pbr == null ? -1 : resolvePadding(region.x(), region.y(), region.width(), region.height(),
                        pbr.sourceX(), pbr.sourceY(), pbr.sourceWidth(), pbr.sourceHeight());
                boolean matchedPbr = pbrPad >= 0;
                FrameSampling pbrSampling = region.fingerprint().sampling();
                byte[][] aoFrames = matchedPbr ? pbr.aoFrames() : null;
                int[] albedo = vendingPanel == null ? region.argb()
                        : vendingPanel.albedo(region.x(), region.y(), region.width(), region.height(), region.argb());
                if (dstWidth == region.width() && dstHeight == region.height()) {
                    if (aoFrames != null && pbr.pbrWidth() == pbr.sourceWidth() && pbr.pbrHeight() == pbr.sourceHeight()) {
                        byte[] aoCur = aoFrames[pbrSampling.current()];
                        byte[] aoNext = aoFrames[pbrSampling.next()];
                        float aoBlend = pbrSampling.blend();
                        if (pbrPad == 0) {
                            for (int i = 0; i < albedo.length; i++) {
                                int ao = lerpUnsignedByte(aoCur[i], aoNext[i], aoBlend);
                                int argb = applyAoToArgb(albedo[i], ao);
                                patch.pixelData.putInt(Integer.reverseBytes(Integer.rotateLeft(argb, 8)));
                            }
                        } else {
                            int sw = pbr.sourceWidth(), sh = pbr.sourceHeight();
                            for (int py = 0; py < dstHeight; py++) {
                                int sy = Math.max(0, Math.min(sh - 1, py - pbrPad));
                                int aoRow = sy * sw;
                                int srcRow = py * dstWidth;
                                for (int px = 0; px < dstWidth; px++) {
                                    int sx = Math.max(0, Math.min(sw - 1, px - pbrPad));
                                    int ao = lerpUnsignedByte(aoCur[aoRow + sx], aoNext[aoRow + sx], aoBlend);
                                    int argb = applyAoToArgb(albedo[srcRow + px], ao);
                                    patch.pixelData.putInt(Integer.reverseBytes(Integer.rotateLeft(argb, 8)));
                                }
                            }
                        }
                    } else {
                        for (int argb : albedo) {
                            // The atlas was created from RGBA bytes. Vanilla submits packed ARGB pixels.
                            patch.pixelData.putInt(Integer.reverseBytes(Integer.rotateLeft(argb, 8)));
                        }
                    }
                } else if (region.width() == dstWidth * 2 && region.height() == dstHeight * 2) {
                    // Match the base atlas on the 2:1 fallback. Picking just the top-left sample
                    // makes thin animated machinery and transparent edges blink after the first tick.
                    int stride = region.width();
                    for (int y = 0; y < dstHeight; y++) {
                        int row = y * 2 * stride;
                        for (int x = 0; x < dstWidth; x++) {
                            int i = row + 2 * x;
                            int argb = averageQuad(albedo[i], albedo[i + 1], albedo[i + stride], albedo[i + stride + 1]);
                            patch.pixelData.putInt(Integer.reverseBytes(Integer.rotateLeft(argb, 8)));
                        }
                    }
                } else {
                    for (int y = 0; y < dstHeight; y++) {
                        int srcRow = y * region.height() / dstHeight * region.width();
                        for (int x = 0; x < dstWidth; x++) {
                            int argb = albedo[srcRow + x * region.width() / dstWidth];
                            patch.pixelData.putInt(Integer.reverseBytes(Integer.rotateLeft(argb, 8)));
                        }
                    }
                }
                patch.pixelData.flip();
                patches.add(patch);
                offset += bytes;
                var indicator = emission == 0 ? null : indicators.get(item.getKey());
                int indicatorPad = indicator == null ? -1 : resolvePadding(region.x(), region.y(),
                        region.width(), region.height(), indicator.sourceX(), indicator.sourceY(),
                        indicator.sourceWidth(), indicator.sourceHeight());
                boolean hasIndicator = indicatorPad >= 0;
                if (hasIndicator) {
                    int emissionBytes = indicator.width() * indicator.height() * Integer.BYTES;
                    int[] innerArgb = extractInnerArgb(region.argb(), region.width(),
                            indicator.sourceWidth(), indicator.sourceHeight(), indicatorPad);
                    var emissivePatch = indicatorPatch(innerArgb, indicator.sourceWidth(), indicator.sourceHeight(),
                            indicator, indicatorScratch.slice(emissionOffset, emissionBytes));
                    emissivePatches.add(emissivePatch);
                    emissionOffset += emissionBytes;
                }
                boolean wroteNorm = false, wroteMat = false;
                if (matchedPbr) {
                    int f0 = pbrSampling.current();
                    int f1 = pbrSampling.next();
                    float blend = pbrSampling.blend();
                    if (normal != 0L && pbr.normalOthFrames() != null) {
                        byte[] s0 = pbr.normalOthFrames()[f0];
                        byte[] s1 = pbr.normalOthFrames()[f1];
                        normalPatches.add(copyBlendedPbrPatch(pbr.pbrX(), pbr.pbrY(), pbr.pbrWidth(), pbr.pbrHeight(),
                                TextureFormat.RG8_UNORM, pbr.pbrWidth() * 2, s0, s1, blend,
                                pbrScratch.slice(pbrOffset, s0.length)));
                        pbrOffset += s0.length;
                        wroteNorm = true;
                    }
                    if (roughness != 0L && pbr.roughnessFrames() != null) {
                        byte[] s0 = pbr.roughnessFrames()[f0];
                        byte[] s1 = pbr.roughnessFrames()[f1];
                        roughnessPatches.add(copyBlendedPbrPatch(pbr.pbrX(), pbr.pbrY(), pbr.pbrWidth(), pbr.pbrHeight(),
                                TextureFormat.R8_UNORM, pbr.pbrWidth(), s0, s1, blend,
                                pbrScratch.slice(pbrOffset, s0.length)));
                        pbrOffset += s0.length;
                        wroteMat = true;
                    }
                    if (metallic != 0L && pbr.metallicFrames() != null) {
                        byte[] s0 = pbr.metallicFrames()[f0];
                        byte[] s1 = pbr.metallicFrames()[f1];
                        metallicPatches.add(copyBlendedPbrPatch(pbr.pbrX(), pbr.pbrY(), pbr.pbrWidth(), pbr.pbrHeight(),
                                TextureFormat.R8_UNORM, pbr.pbrWidth(), s0, s1, blend,
                                pbrScratch.slice(pbrOffset, s0.length)));
                        pbrOffset += s0.length;
                    }
                    if (heightTex != 0L && pbr.heightFrames() != null) {
                        byte[] s0 = pbr.heightFrames()[f0];
                        byte[] s1 = pbr.heightFrames()[f1];
                        heightPatches.add(copyBlendedPbrPatch(pbr.pbrX(), pbr.pbrY(), pbr.pbrWidth(), pbr.pbrHeight(),
                                TextureFormat.R8_UNORM, pbr.pbrWidth(), s0, s1, blend,
                                pbrScratch.slice(pbrOffset, s0.length)));
                        pbrOffset += s0.length;
                    }
                    if (sssThickness != 0L && pbr.sssFrames() != null) {
                        byte[] s0 = pbr.sssFrames()[f0];
                        byte[] s1 = pbr.sssFrames()[f1];
                        sssPatches.add(copyBlendedPbrPatch(pbr.pbrX(), pbr.pbrY(), pbr.pbrWidth(), pbr.pbrHeight(),
                                TextureFormat.RGBA8_UNORM, pbr.pbrWidth() * 4, s0, s1, blend,
                                pbrScratch.slice(pbrOffset, s0.length)));
                        pbrOffset += s0.length;
                    }
                    if (!hasIndicator && emission != 0L && pbr.emissiveAlphaFrames() != null) {
                        int emissionBytes = pbr.emWidth() * pbr.emHeight() * Integer.BYTES;
                        int[] innerArgb = extractInnerArgb(region.argb(), region.width(),
                                pbr.sourceWidth(), pbr.sourceHeight(), pbrPad);
                        emissivePatches.add(authoredEmissionPatch(innerArgb, pbr.sourceWidth(), pbr.sourceHeight(),
                                pbr, pbr.emissiveAlphaFrames()[f0], pbr.emissiveAlphaFrames()[f1], blend,
                                indicatorScratch.slice(emissionOffset, emissionBytes)));
                        emissionOffset += emissionBytes;
                    }
                }
                var autoTile = animatedAutoPbr.get(item.getKey());
                int autoPad = autoTile == null ? -1 : resolvePadding(region.x(), region.y(),
                        region.width(), region.height(), autoTile.sourceX(), autoTile.sourceY(),
                        autoTile.sourceWidth(), autoTile.sourceHeight());
                if (autoPad >= 0) {
                    int[] innerArgb = extractInnerArgb(albedo, region.width(),
                            autoTile.sourceWidth(), autoTile.sourceHeight(), autoPad);
                    int pw = autoTile.pbrWidth(), ph = autoTile.pbrHeight();
                    int pbrPixels = pw * ph;
                    if (!wroteNorm && normal != 0L && autoTile.writeNormal()) {
                        ByteBuffer dst = pbrScratch.slice(pbrOffset, pbrPixels * 2);
                        AutoPbrClassifier.writeNormalOthFromArgb(autoTile.surface(), innerArgb,
                                autoTile.sourceWidth(), autoTile.sourceHeight(), pw, ph, dst);
                        normalPatches.add(wrapPbrPatch(autoTile.pbrX(), autoTile.pbrY(), pw, ph,
                                TextureFormat.RG8_UNORM, pw * 2, dst));
                        pbrOffset += pbrPixels * 2;
                    }
                    if (!wroteMat && autoTile.writeMaterial() && (roughness != 0L || metallic != 0L)) {
                        ByteBuffer roughDst = roughness != 0L ? pbrScratch.slice(pbrOffset, pbrPixels) : null;
                        if (roughDst != null) pbrOffset += pbrPixels;
                        ByteBuffer metalDst = metallic != 0L ? pbrScratch.slice(pbrOffset, pbrPixels) : null;
                        if (metalDst != null) pbrOffset += pbrPixels;
                        AutoPbrClassifier.writeMaterialFromArgb(autoTile.surface(), innerArgb,
                                autoTile.sourceWidth(), autoTile.sourceHeight(), pw, ph, roughDst, metalDst);
                        if (roughDst != null) {
                            roughnessPatches.add(wrapPbrPatch(autoTile.pbrX(), autoTile.pbrY(), pw, ph,
                                    TextureFormat.R8_UNORM, pw, roughDst));
                        }
                        if (metalDst != null) {
                            metallicPatches.add(wrapPbrPatch(autoTile.pbrX(), autoTile.pbrY(), pw, ph,
                                    TextureFormat.R8_UNORM, pw, metalDst));
                        }
                    }
                }
            }
            var entries = new ArrayList<TextureBatchEntry>(6);
            entries.add(batchEntry(texture, patches));
            if (!emissivePatches.isEmpty()) entries.add(batchEntry(emission, emissivePatches));
            if (!normalPatches.isEmpty()) entries.add(batchEntry(normal, normalPatches));
            if (!roughnessPatches.isEmpty()) entries.add(batchEntry(roughness, roughnessPatches));
            if (!metallicPatches.isEmpty()) entries.add(batchEntry(metallic, metallicPatches));
            if (!heightPatches.isEmpty()) entries.add(batchEntry(heightTex, heightPatches));
            if (!sssPatches.isEmpty()) entries.add(batchEntry(sssThickness, sssPatches));
            var update = new TexturePatchInfo();
            update.entries = entries.toArray(TextureBatchEntry[]::new);
            uploader.accept(update);
            for (var item : pending.entrySet()) {
                lastUploaded.put(item.getKey(), item.getValue().fingerprint());
            }
            if (updates == 0) LogManager.getLogger("RTXRemixGTNH").info("RTX Remix updated animated {} atlas texels.",
                    itemSprites == null ? "block" : "item");
            updates += patches.size();
            pbrUpdates += normalPatches.size() + roughnessPatches.size() + metallicPatches.size()
                    + heightPatches.size() + sssPatches.size();
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix {} atlas updates are unavailable.",
                    itemSprites == null ? "block" : "item", error);
        } finally {
            pending.clear();
            pendingBytes = 0;
        }
    }

    private static int averageQuad(int a, int b, int c, int d) {
        // Each pair has one byte of headroom per channel for the four-way sum.
        int mask = 0x00ff00ff;
        int rb = (a & mask) + (b & mask) + (c & mask) + (d & mask) + 0x00020002;
        int ag = ((a >>> 8) & mask) + ((b >>> 8) & mask) + ((c >>> 8) & mask) + ((d >>> 8) & mask) + 0x00020002;
        return ((rb >>> 2) & mask) | (((ag >>> 2) & mask) << 8);
    }

    private static TexturePatch indicatorPatch(int[] sourceArgb, int sourceWidth, int sourceHeight,
            AtlasMaterials.IndicatorTile tile, ByteBuffer pixels) {
        var patch = new TexturePatch();
        patch.dstX = tile.x();
        patch.dstY = tile.y();
        patch.width = tile.width();
        patch.height = tile.height();
        patch.format = TextureFormat.RGBA8_SRGB;
        patch.rowPitch = tile.width() * Integer.BYTES;
        patch.pixelData = pixels;
        for (int y = 0; y < tile.height(); y++) {
            int sourceRow = y * sourceHeight / tile.height() * sourceWidth;
            for (int x = 0; x < tile.width(); x++) {
                int sourceX = x * sourceWidth / tile.width();
                AtlasMaterials.writeAnimatedIndicator(pixels, sourceArgb[sourceRow + sourceX], tile.mask(),
                        x, y, tile.width(), tile.height());
            }
        }
        pixels.flip();
        return patch;
    }

    private static TextureBatchEntry batchEntry(long handle, ArrayList<TexturePatch> patches) {
        var entry = new TextureBatchEntry();
        entry.handle = handle;
        entry.patches = patches.toArray(TexturePatch[]::new);
        return entry;
    }

    private static TexturePatch wrapPbrPatch(int dstX, int dstY, int w, int h, int format, int rowPitch,
            ByteBuffer dst) {
        var patch = new TexturePatch();
        patch.dstX = dstX;
        patch.dstY = dstY;
        patch.width = w;
        patch.height = h;
        patch.format = format;
        patch.rowPitch = rowPitch;
        patch.pixelData = dst;
        return patch;
    }

    private static TexturePatch copyBlendedPbrPatch(int dstX, int dstY, int w, int h, int format, int rowPitch,
            byte[] src0, byte[] src1, float blend, ByteBuffer dst) {
        if (blend <= 0.001f || src0 == src1) {
            dst.put(src0).flip();
        } else {
            for (int i = 0; i < src0.length; i++) {
                dst.put((byte) lerpUnsignedByte(src0[i], src1[i], blend));
            }
            dst.flip();
        }
        return wrapPbrPatch(dstX, dstY, w, h, format, rowPitch, dst);
    }

    private static int lerpUnsignedByte(byte a, byte b, float t) {
        int ia = Byte.toUnsignedInt(a);
        if (t <= 0.001f) return ia;
        int ib = Byte.toUnsignedInt(b);
        return Math.round(ia + (ib - ia) * t);
    }

    private static int applyAoToArgb(int argb, int ao) {
        if (ao >= 255) return argb;
        int a = argb & 0xFF000000;
        int r = ((argb >>> 16) & 255) * ao / 255;
        int g = ((argb >>> 8) & 255) * ao / 255;
        int b = (argb & 255) * ao / 255;
        return a | (r << 16) | (g << 8) | b;
    }

    private static TexturePatch authoredEmissionPatch(int[] sourceArgb, int sourceWidth, int sourceHeight,
            AtlasMaterials.AnimatedPbrTile tile,
            byte[] alphaFrame0, byte[] alphaFrame1, float blend, ByteBuffer pixels) {
        var patch = new TexturePatch();
        patch.dstX = tile.emX();
        patch.dstY = tile.emY();
        patch.width = tile.emWidth();
        patch.height = tile.emHeight();
        patch.format = TextureFormat.RGBA8_SRGB;
        patch.rowPitch = tile.emWidth() * Integer.BYTES;
        patch.pixelData = pixels;
        for (int y = 0; y < tile.emHeight(); y++) {
            int sourceRow = y * sourceHeight / tile.emHeight() * sourceWidth;
            int alphaRow = y * tile.emWidth();
            for (int x = 0; x < tile.emWidth(); x++) {
                int brightness = lerpUnsignedByte(alphaFrame0[alphaRow + x], alphaFrame1[alphaRow + x], blend);
                if (brightness == 0) {
                    pixels.putInt(0);
                } else {
                    int sourceX = x * sourceWidth / tile.emWidth();
                    int argb = sourceArgb[sourceRow + sourceX];
                    pixels.put(AtlasMaterials.encodeAuthoredEmissionChannel(argb >>> 16 & 255, brightness))
                            .put(AtlasMaterials.encodeAuthoredEmissionChannel(argb >>> 8 & 255, brightness))
                            .put(AtlasMaterials.encodeAuthoredEmissionChannel(argb & 255, brightness))
                            .put((byte) 255);
                }
            }
        }
        pixels.flip();
        return patch;
    }

    record FrameSampling(int current, int next, float blend) {}

    private static final java.lang.reflect.Method INTERPOLATE_METHOD = findInterpolateMethod();

    private static java.lang.reflect.Method findInterpolateMethod() {
        try {
            var m = AnimationMetadataSection.class.getMethod("isInterpolate");
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static boolean isInterpolated(AnimationMetadataSection meta) {
        if (INTERPOLATE_METHOD == null || meta == null) return false;
        try {
            return Boolean.TRUE.equals(INTERPOLATE_METHOD.invoke(meta));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    static FrameSampling resolveSpriteFrameSampling(TextureAtlasSprite sprite, int stripFrameCount) {
        if (stripFrameCount <= 1 || sprite == null) return new FrameSampling(0, 0, 0f);
        if (sprite instanceof TextureAtlasSpriteAccessor accessor) {
            int counter = accessor.remixGtnh$frameCounter();
            AnimationMetadataSection meta = accessor.remixGtnh$animationMetadata();
            if (meta != null && meta.getFrameCount() > 0) {
                int seqLen = meta.getFrameCount();
                int curSeq = Math.floorMod(counter, seqLen);
                int cur = Math.floorMod(meta.getFrameIndex(curSeq), stripFrameCount);
                if (isInterpolated(meta)) {
                    int nextSeq = (curSeq + 1) % seqLen;
                    int next = Math.floorMod(meta.getFrameIndex(nextSeq), stripFrameCount);
                    int frameTime = Math.max(1, meta.getFrameTimeSingle(curSeq));
                    int tick = Math.max(0, Math.min(frameTime - 1, accessor.remixGtnh$tickCounter()));
                    float blend = frameTime > 1 ? (float) tick / (float) frameTime : 0f;
                    return new FrameSampling(cur, next, blend);
                }
                return new FrameSampling(cur, cur, 0f);
            }
            int cur = Math.floorMod(counter, stripFrameCount);
            return new FrameSampling(cur, cur, 0f);
        }
        return new FrameSampling(0, 0, 0f);
    }

    static int resolveSpriteFrameIndex(TextureAtlasSprite sprite, int stripFrameCount) {
        return resolveSpriteFrameSampling(sprite, stripFrameCount).current();
    }

    public void invalidate() {
        bindGeneration++;
        renderThread = null;
        itemSprites = null;
        atlas = 0;
        texture = 0;
        emission = 0;
        normal = 0;
        roughness = 0;
        metallic = 0;
        heightTex = 0;
        sssThickness = 0;
        width = 0;
        height = 0;
        targetWidth = 0;
        targetHeight = 0;
        columns = 0;
        failed = false;
        vendingPanel = null;
        indicators = Map.of();
        animatedPbr = Map.of();
        animatedAutoPbr = Map.of();
        pending.clear();
        lastUploaded.clear();
        usage.beginFrame();
        if (pixelScratch != null) {
            freer.accept(pixelScratch);
            pixelScratch = null;
        }
        if (indicatorScratch != null) {
            freer.accept(indicatorScratch);
            indicatorScratch = null;
        }
        if (pbrScratch != null) {
            freer.accept(pbrScratch);
            pbrScratch = null;
        }
        pendingBytes = 0;
        updates = 0;
        pbrUpdates = 0;
        skippedDuplicateUpdates = 0;
    }

    long updatedRegions() { return updates; }

    long pbrUpdatedRegions() { return pbrUpdates; }

    long skippedDuplicateUpdates() { return skippedDuplicateUpdates; }

    private record TileFingerprint(int width, int height, long hashA, long hashB, FrameSampling sampling) {}

    private record Region(int x, int y, int width, int height, int[] argb, TileFingerprint fingerprint,
            long generation) {}
}
