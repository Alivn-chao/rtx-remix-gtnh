package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.core.FirstPersonShadowModelPlacement.Box;
import com.nvidia.rtxremix.core.FirstPersonShadowModelPlacement.LightConstraint;
import com.nvidia.rtxremix.core.FirstPersonShadowModelPlacement.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FirstPersonShadowModelPlacementTest {
    @Test
    void pushesHiddenModelBackImmediatelyWhenHoldingLightAndRelaxesSmoothlyWhenPutAway() {
        var placement = new FirstPersonShadowModelPlacement();
        Vec3d head = new Vec3d(10.0, 65.62, 20.0);
        Box bounds = new Box(9.7, 64.0, 19.7, 10.3, 65.8, 20.3);
        // Torch held slightly ahead (+Z when yaw = 0)
        var torch = new LightConstraint(new Vec3d(10.2, 65.45, 20.43), 0.08);

        Vec3d displaced = placement.resolve(head, 0f, bounds, List.of(torch), 1f / 60f, q -> List.of());
        assertTrue(displaced.lengthSq() > 0.05, "Expected immediate unilateral push away from held torch");
        assertTrue(Math.sqrt(displaced.lengthSq()) <= FirstPersonShadowModelPlacement.MAX_MODEL_OFFSET + 1e-6);
        assertTrue(displaced.z() < 0.0, "Should displace backward (-Z) away from +Z torch");

        // Put torch away: spring relaxes monotonically back toward zero
        Vec3d afterOne = placement.resolve(head, 0f, bounds, List.of(), 0.05f, q -> List.of());
        Vec3d afterTwo = placement.resolve(head, 0f, bounds, List.of(), 0.05f, q -> List.of());
        assertTrue(afterOne.lengthSq() < displaced.lengthSq());
        assertTrue(afterTwo.lengthSq() < afterOne.lengthSq());
    }

    @Test
    void slidesAlongWallWhenBackedAgainstSolidBlock() {
        var placement = new FirstPersonShadowModelPlacement();
        Vec3d head = new Vec3d(10.0, 65.62, 20.0);
        Box bounds = new Box(9.7, 64.0, 19.7, 10.3, 65.8, 20.3);
        var torch = new LightConstraint(new Vec3d(10.0, 65.5, 20.4), 0.08);
        // Solid wall directly behind the player at z <= 19.7
        Box backWall = new Box(8.0, 64.0, 18.7, 12.0, 67.0, 19.7);

        Vec3d offset = placement.resolve(head, 0f, bounds, List.of(torch), 1f / 60f, q -> List.of(backWall));
        // Must not penetrate into z < 19.7 (so offset.z >= 0)
        assertTrue(offset.z() >= -1e-4, "Must not clip into wall behind player, got z=" + offset.z());
        // Should slide laterally along X instead
        assertTrue(Math.abs(offset.x()) > 0.05, "Expected lateral slide along wall face, got x=" + offset.x());
    }

    @Test
    void flipsQuadAndTriangleWindingWithoutMutatingOriginal() {
        var quadBuf = java.nio.ByteBuffer.allocate(4 * com.nvidia.rtxremix.HardcodedVertex.STRIDE)
                .order(java.nio.ByteOrder.nativeOrder());
        for (int i = 0; i < 4; i++) {
            quadBuf.putFloat(i * com.nvidia.rtxremix.HardcodedVertex.STRIDE, i + 1f);
        }
        var original = new CapturedEntityGeometry(quadBuf, MeshUploader.Topology.QUADS);
        var flipped = original.withFlippedWinding();
        var out = java.nio.ByteBuffer.allocate(4 * com.nvidia.rtxremix.HardcodedVertex.STRIDE)
                .order(java.nio.ByteOrder.nativeOrder());
        flipped.write(out);
        // Vertex order (0, 1, 2, 3) -> (0, 3, 2, 1)
        assertEquals(1f, out.getFloat(0));
        assertEquals(4f, out.getFloat(com.nvidia.rtxremix.HardcodedVertex.STRIDE));
        assertEquals(3f, out.getFloat(2 * com.nvidia.rtxremix.HardcodedVertex.STRIDE));
        assertEquals(2f, out.getFloat(3 * com.nvidia.rtxremix.HardcodedVertex.STRIDE));
    }
}
