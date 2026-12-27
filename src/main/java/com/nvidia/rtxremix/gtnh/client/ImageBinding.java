package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

import static org.lwjgl.opengl.GL45C.*;

@Lwjgl3Aware
record ImageBinding(int texture, int level, boolean layered, int layer, int access, int format) {
    static ImageBinding read(int unit) {
        return new ImageBinding(glGetIntegeri(GL_IMAGE_BINDING_NAME, unit),
                glGetIntegeri(GL_IMAGE_BINDING_LEVEL, unit), glGetIntegeri(GL_IMAGE_BINDING_LAYERED, unit) != 0,
                glGetIntegeri(GL_IMAGE_BINDING_LAYER, unit), glGetIntegeri(GL_IMAGE_BINDING_ACCESS, unit),
                glGetIntegeri(GL_IMAGE_BINDING_FORMAT, unit));
    }

    void restore(int unit) {
        glBindImageTexture(unit, texture, level, layered, layer, access, format);
    }
}
