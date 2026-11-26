package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoDomeEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;

import java.nio.ByteBuffer;
import java.util.function.LongSupplier;

/** Owns an environment light and the texture it samples. Render thread only. */
public final class RemixDomeLight implements AutoCloseable {
    public record ImageLayout(int width, int height, int format, int rowPitch) {}

    private final RemixAPI api;
    private final RemixTextureStore textures;
    private final LongSupplier nextHash;
    private final TexturePatch patch = new TexturePatch();
    private final TextureBatchEntry entry = new TextureBatchEntry();
    private final TexturePatchInfo update = new TexturePatchInfo();
    private long texture;
    private long light;
    private RemixTextureStore.Texture colorReference;
    private ImageLayout layout;
    private float radiance;

    public RemixDomeLight(RemixAPI api, RemixTextureStore textures, LongSupplier nextHash) {
        this.api = api;
        this.textures = textures;
        this.nextHash = nextHash;
        entry.patches = new TexturePatch[]{patch};
        update.entries = new TextureBatchEntry[]{entry};
    }

    /** Updates the color image in place when the environment light can be reused. */
    public boolean upload(ImageLayout image, float radianceScale, ByteBuffer pixels) {
        if (light == 0 || !image.equals(layout) || radiance != radianceScale) {
            replace(image, radianceScale, pixels);
            return true;
        }
        patch.pixelData = pixels;
        try {
            api.updateTextureFromMemory(update);
        } finally {
            patch.pixelData = null;
        }
        return false;
    }

    public void replace(ImageLayout image, float radianceScale, ByteBuffer pixels) {
        close();
        texture = textures.createFromMemory(TextureFromMemoryInfo.builder().hash(nextHash.getAsLong())
                .format(image.format()).size(image.width(), image.height()).pixelData(pixels).build());
        try {
            var reference = textures.reference(texture);
            var dome = new LightInfoDomeEXT();
            dome.setColorTexture(texture);
            light = api.createLight(LightInfo.builder().hash(nextHash.getAsLong())
                    .radiance(radianceScale, radianceScale, radianceScale).domeExt(dome).build());
            reference.retain();
            colorReference = reference;
        } catch (RuntimeException | LinkageError error) {
            try {
                close();
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        }
        layout = image;
        radiance = radianceScale;
        entry.handle = texture;
        patch.width = image.width();
        patch.height = image.height();
        patch.rowPitch = image.rowPitch();
        patch.format = image.format();
    }

    public void draw() {
        if (light != 0) api.drawLightInstance(light);
    }

    @Override
    public void close() {
        if (light != 0) {
            api.destroyLight(light);
            light = 0;
            colorReference.release();
            colorReference = null;
        }
        if (texture != 0) {
            textures.destroy(texture);
            texture = 0;
        }
        layout = null;
        entry.handle = 0;
    }
}
