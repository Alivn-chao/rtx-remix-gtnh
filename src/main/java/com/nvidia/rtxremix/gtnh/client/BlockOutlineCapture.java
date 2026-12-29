package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.RemixBlockOutlinePass;
import com.nvidia.rtxremix.core.SceneCamera;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.World;

/**
 * Evaluates 1.7.10 targeted-block selection bounds and forwards camera-relative
 * edges to {@link RemixBlockOutlinePass}.
 */
final class BlockOutlineCapture {
    private static final float OUTLINE_WIDTH_PIXELS = 2.5F;
    private static final double REFERENCE_FRAMEBUFFER_WIDTH_PIXELS = 1920.0;
    private static final double MIN_FOV_DEGREES = 1.0;
    private static final double MAX_FOV_DEGREES = 179.0;
    private static final double BOX_EXPAND = 0.002;

    private BlockOutlineCapture() {}

    static boolean capture(RemixBlockOutlinePass pass, Minecraft game, SceneCamera camera,
            EntityPlayer player, MovingObjectPosition hit, int subID) {
        if (pass == null || game == null || camera == null || player == null || hit == null) return false;
        if (subID != 0 || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            pass.discardCapture();
            return false;
        }
        World world = game.theWorld;
        if (world == null) {
            pass.discardCapture();
            return false;
        }
        Block block = world.getBlock(hit.blockX, hit.blockY, hit.blockZ);
        if (block == null || block.getMaterial() == Material.air) {
            pass.discardCapture();
            return false;
        }
        block.setBlockBoundsBasedOnState(world, hit.blockX, hit.blockY, hit.blockZ);
        AxisAlignedBB box = block.getSelectedBoundingBoxFromPool(world, hit.blockX, hit.blockY, hit.blockZ);
        if (box == null) {
            pass.discardCapture();
            return false;
        }
        box = box.expand(BOX_EXPAND, BOX_EXPAND, BOX_EXPAND);
        var framebuffer = game.getFramebuffer();
        if (framebuffer == null || framebuffer.framebufferWidth <= 0 || framebuffer.framebufferHeight <= 0) {
            pass.discardCapture();
            return false;
        }

        double camX = camera.eyeX();
        double camY = camera.eyeY();
        double camZ = camera.eyeZ();
        var edges = RemixBlockOutlinePass.edgesForBox(
                box.minX - camX, box.minY - camY, box.minZ - camZ,
                box.maxX - camX, box.maxY - camY, box.maxZ - camZ);

        double fovDegrees = camera.parameters().fovYInDegrees;
        if (!Double.isFinite(fovDegrees) || fovDegrees <= 0.0) fovDegrees = 70.0;
        fovDegrees = Math.max(MIN_FOV_DEGREES, Math.min(MAX_FOV_DEGREES, fovDegrees));
        double tanHalfFov = Math.tan(Math.toRadians(fovDegrees) * 0.5);
        double lineWidthPixels = OUTLINE_WIDTH_PIXELS
                * Math.max(1.0, framebuffer.framebufferWidth / REFERENCE_FRAMEBUFFER_WIDTH_PIXELS);

        pass.capture(world, camX, camY, camZ, tanHalfFov, lineWidthPixels, framebuffer.framebufferHeight, edges);
        return pass.hasPendingCapture();
    }
}
