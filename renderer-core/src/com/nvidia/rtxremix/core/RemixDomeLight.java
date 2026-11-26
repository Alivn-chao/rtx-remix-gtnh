package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoDomeEXT;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

/** Manages the scene's environment image and updates its light. Render thread only. */
public final class RemixDomeLight implements AutoCloseable {
    public record ImageLayout(int width, int height, int format, int rowPitch) {}

    private final Consumer<TexturePatchInfo> patchTexture;
    private final RemixTextureStore textures;
    private final RemixLightStore lights;
    private final TexturePatch patch = new TexturePatch();
    private final TextureBatchEntry entry = new TextureBatchEntry();
    private final TexturePatchInfo update = new TexturePatchInfo();
    private long texture;
    private RemixLightStore.Light light;
    private ImageLayout layout;
    private float radiance;

    RemixDomeLight(Consumer<TexturePatchInfo> patchTexture, RemixTextureStore textures, RemixLightStore lights) {
        this.patchTexture = patchTexture;
        this.textures = textures;
        this.lights = lights;
        entry.patches = new TexturePatch[]{patch};
        update.entries = new TextureBatchEntry[]{entry};
    }

    /** Updates the color image in place when the environment light can be reused. */
    public boolean upload(ImageLayout image, float radianceScale, ByteBuffer pixels) {
        if (light == null || !light.isAlive() || !image.equals(layout) || radiance != radianceScale) {
            replace(image, radianceScale, pixels);
            return true;
        }
        patch.pixelData = pixels;
        try {
            patchTexture.accept(update);
        } finally {
            patch.pixelData = null;
        }
        return false;
    }

    public void replace(ImageLayout image, float radianceScale, ByteBuffer pixels) {
        close();
        texture = textures.createFromMemory(TextureFromMemoryInfo.builder().hash(lights.allocateHash())
                .format(image.format()).size(image.width(), image.height()).pixelData(pixels).build());
        try {
            var dome = new LightInfoDomeEXT();
            dome.setColorTexture(texture);
            light = lights.create(LightInfo.builder()
                    .radiance(radianceScale, radianceScale, radianceScale).domeExt(dome).build(), lights.allocateHash());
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
        if (light != null) light.draw();
    }

    @Override
    public void close() {
        if (light != null) {
            light.close();
            light = null;
        }
        if (texture != 0) {
            textures.destroy(texture);
            texture = 0;
        }
        layout = null;
        entry.handle = 0;
    }
}
