package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.Float3D;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MaterialInfoTranslucentEXT;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.util.IIcon;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Supplies dye-specific absorption for Remix paths that read the volume constant. */
final class StainedGlassVolumes {
    private static final int QUAD_BYTES = 4 * HardcodedVertex.STRIDE;
    private static final int UNKNOWN_DYE = 16;

    private StainedGlassVolumes() {}

    static List<Batch> split(TerrainSurface source) {
        var prepared = source.prepare();
        var vertices = ByteBuffer.wrap(prepared.data()).order(ByteOrder.nativeOrder());
        var groups = new int[vertices.remaining() / QUAD_BYTES];
        var sizes = new int[UNKNOWN_DYE + 1];
        int groupsUsed = 0;
        for (int quad = 0; quad < groups.length; quad++) {
            int dye = source.media().stainedGlassDye(vertices, quad * QUAD_BYTES, source.layer());
            int group = dye < 0 ? UNKNOWN_DYE : dye;
            groups[quad] = group;
            if (sizes[group] == 0) groupsUsed++;
            sizes[group] += QUAD_BYTES;
        }
        if (groupsUsed == 1) return List.of(new Batch(prepared, dyeForGroup(groups[0])));

        var buffers = new ByteBuffer[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            if (sizes[i] != 0) buffers[i] = ByteBuffer.allocate(sizes[i]);
        }
        for (int quad = 0; quad < groups.length; quad++) {
            buffers[groups[quad]].put(prepared.data(), quad * QUAD_BYTES, QUAD_BYTES);
        }
        var batches = new ArrayList<Batch>(groupsUsed);
        for (int i = 0; i < buffers.length; i++) {
            if (buffers[i] == null) continue;
            var surface = new TerrainSurface(source.format(), source.layer(), buffers[i].array(), true,
                    source.media(), source.emission(), source.synthesized());
            batches.add(new Batch(surface, dyeForGroup(i)));
        }
        return batches;
    }

    private static int dyeForGroup(int i) { return i == UNKNOWN_DYE ? -1 : i; }

    static Tint sample(ByteBuffer pixels, int atlasWidth, int atlasHeight, IIcon icon) {
        return sample(pixels, atlasWidth, atlasHeight, icon, 255);
    }

    static Tint sample(ByteBuffer pixels, int atlasWidth, int atlasHeight, IIcon icon, int maxAlpha) {
        if (!(icon instanceof TextureAtlasSprite sprite) || "missingno".equals(sprite.getIconName())) return null;
        return sample(pixels, atlasWidth, atlasHeight, sprite.getOriginX(), sprite.getOriginY(),
                sprite.getIconWidth(), sprite.getIconHeight(), maxAlpha);
    }

    static Tint sample(ByteBuffer pixels, int atlasWidth, int atlasHeight, int x, int y, int width, int height) {
        return sample(pixels, atlasWidth, atlasHeight, x, y, width, height, 255);
    }

    static Tint sample(ByteBuffer pixels, int atlasWidth, int atlasHeight, int x, int y, int width, int height,
            int maxAlpha) {
        if (x < 0 || y < 0 || width <= 0 || height <= 0 || x + width > atlasWidth || y + height > atlasHeight) return null;
        double red = 0, green = 0, blue = 0, weight = 0;
        for (int row = y; row < y + height; row++) {
            for (int col = x; col < x + width; col++) {
                int offset = (row * atlasWidth + col) * 4;
                int alpha = pixels.get(offset + 3) & 255;
                if (alpha == 0 || alpha > maxAlpha) continue;
                // Atlas alpha describes the raster compositing coverage. Only the RGB describes the dye.
                red += alpha * linear(pixels.get(offset));
                green += alpha * linear(pixels.get(offset + 1));
                blue += alpha * linear(pixels.get(offset + 2));
                weight += alpha;
            }
        }
        return weight == 0 ? null : new Tint((float) (red / weight), (float) (green / weight), (float) (blue / weight));
    }

    private static float linear(byte channel) {
        return TranslucentMaterialProfile.srgbToLinear((channel & 255) / 255f);
    }

    record Batch(TerrainSurface surface, int dye) {}

    record Tint(float red, float green, float blue) {
        void apply(MaterialInfoTranslucentEXT material) {
            var base = material.transmittanceColor;
            material.transmittanceColor = new Float3D(base.x * red, base.y * green, base.z * blue);
        }
    }
}
