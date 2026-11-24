package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.Transform;

/** Owns the native instance that places one uploaded terrain layer in the scene. */
final class RetainedTerrainInstance {
    private long handle;
    private int originX;
    private int originZ;
    private long blend;

    void show(RemixAPI api, long mesh, Transform transform, int category, long blend, int originX, int originZ) {
        if (handle == 0) {
            handle = api.sceneInstanceAdd(mesh, transform.matrix, category, 0, blend);
        } else {
            if (this.originX == originX && this.originZ == originZ && this.blend == blend) return;
            api.sceneInstanceUpdate(handle, mesh, transform.matrix, category, 0, blend);
        }
        this.originX = originX;
        this.originZ = originZ;
        this.blend = blend;
    }

    void hide(RemixAPI api) {
        if (handle == 0) return;
        api.sceneInstanceRemove(handle);
        handle = 0;
    }
}
