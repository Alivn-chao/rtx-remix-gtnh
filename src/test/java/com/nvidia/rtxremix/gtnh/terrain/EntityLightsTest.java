package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.SceneCamera;
import net.minecraft.block.Block;
import net.minecraft.block.BlockTorch;
import net.minecraft.block.material.Material;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityLightsTest {
    private static SceneCamera cameraLookingPlusZ(double x, double y, double z) {
        var camera = new SceneCamera();
        var view = new Matrix4f().lookAt(0, 0, 0, 0, 0, 1, 0, 1, 0);
        var projection = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 256f);
        camera.update(view, projection, x, y, z);
        return camera;
    }

    @Test
    void mirrorsFirstPersonOffhandLightToLeftSideOfCamera() {
        var camera = cameraLookingPlusZ(10, 65, 20);
        var view = camera.parameters();

        var main = EntityLights.firstPersonHand(null, camera, 0.08f, false);
        var off = EntityLights.firstPersonHand(null, camera, 0.08f, true);

        assertEquals(10 + view.forward.x * 0.43 + view.right.x * 0.23 - view.up.x * 0.17, main.x(), 1e-5);
        assertEquals(10 + view.forward.x * 0.43 - view.right.x * 0.23 - view.up.x * 0.17, off.x(), 1e-5);
        assertEquals(main.y(), off.y(), 1e-5);
        assertEquals(main.z(), off.z(), 1e-5);
        assertEquals(10 + view.forward.x * 0.43, (main.x() + off.x()) * 0.5, 1e-5);
        assertTrue(Math.abs(main.x() - off.x()) > 0.45);
    }

    @Test
    void mirrorsWorldHandLightToLeftSideAcrossYawAngles() {
        var base = new EntityLights.Point(100, 64, 200);
        var entity = new EntityLivingBase(null) {
            @Override public ItemStack getHeldItem() { return null; }
            @Override public ItemStack getEquipmentInSlot(int slot) { return null; }
            @Override public void setCurrentItemOrArmor(int slot, ItemStack stack) {}
            @Override public ItemStack[] getLastActiveItems() { return new ItemStack[0]; }
        };
        entity.width = 0.6f;
        entity.height = 1.8f;

        // Facing +Z (yaw = 0): right hand is -X, left/offhand is +X.
        entity.prevRenderYawOffset = entity.renderYawOffset = 0f;
        var mainZ = EntityLights.worldHand(entity, base, 1f, false);
        var offZ = EntityLights.worldHand(entity, base, 1f, true);
        assertTrue(mainZ.x() < base.x() && offZ.x() > base.x());
        assertEquals(base.x(), (mainZ.x() + offZ.x()) * 0.5, 1e-5);
        assertEquals(mainZ.z(), offZ.z(), 1e-5);
        assertEquals(base.z() + 0.25, offZ.z(), 1e-5);

        // Facing -X (yaw = 90): right hand is -Z, left/offhand is +Z.
        entity.prevRenderYawOffset = entity.renderYawOffset = 90f;
        var mainX = EntityLights.worldHand(entity, base, 1f, false);
        var offX = EntityLights.worldHand(entity, base, 1f, true);
        assertTrue(mainX.z() < base.z() && offX.z() > base.z());
        assertEquals(base.z(), (mainX.z() + offX.z()) * 0.5, 1e-5);
        assertEquals(base.x() - 0.25, offX.x(), 1e-5);
    }

    @Test
    void collectsOffhandAloneBothHandsAndDeduplicatesBackhandSwap() {
        var torchBlock = new BlockTorch() {
            { setLightLevel(14f / 15f); }
        };
        var lampBlock = new Block(Material.glass) {
            { setLightLevel(1.0f); }
        };
        var torchItem = new ItemBlock(torchBlock);
        var lampItem = new ItemBlock(lampBlock);
        var camera = cameraLookingPlusZ(10, 65, 20);
        var lights = new EntityLights(null, p -> null, false);

        // Offhand only: emits a left-hand Slot.OFFHAND light for the local player.
        var offTorch = new ItemStack(torchItem);
        lights.collectHands(7, true, true, null, null, offTorch, null, camera, 1f, 0, null, null);
        var snap = lights.selectedSnapshot();
        assertEquals(1, snap.size());
        var offKey = new EntityLights.Key(7, EntityLights.Slot.OFFHAND);
        var mainKey = new EntityLights.Key(7, EntityLights.Slot.HELD);
        assertTrue(snap.containsKey(offKey));
        assertFalse(snap.containsKey(mainKey));

        // Mainhand + distinct offhand: both lights are emitted on opposite sides of the camera.
        lights.reset();
        var mainLamp = new ItemStack(lampItem);
        lights.collectHands(7, true, true, null, mainLamp, offTorch, null, camera, 1f, 0, null, null);
        snap = lights.selectedSnapshot();
        assertEquals(2, snap.size());
        var mainPlacement = snap.get(mainKey);
        var offPlacement = snap.get(offKey);
        assertNotNull(mainPlacement);
        assertNotNull(offPlacement);
        assertNotEquals(mainPlacement.x(), offPlacement.x(), 0.4f);
        assertEquals(0.08f, offPlacement.spectrum().radius(), 1e-5f);
        assertEquals(0.18f, mainPlacement.spectrum().radius(), 1e-5f);

        // Backhand temporary swap (same ItemStack reference in both slots): emits only once in offhand.
        lights.reset();
        lights.collectHands(7, true, true, null, offTorch, offTorch, null, camera, 1f, 0, null, null);
        snap = lights.selectedSnapshot();
        assertEquals(1, snap.size());
        assertTrue(snap.containsKey(offKey));
        assertFalse(snap.containsKey(mainKey));
    }
}
