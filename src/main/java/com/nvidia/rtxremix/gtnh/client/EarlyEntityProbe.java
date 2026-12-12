package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.SceneCamera;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelPig;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.entity.passive.EntityPig;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Opt-in, CPU-only Pass 0 comparison against this frame's real renderer callbacks. */
final class EarlyEntityProbe {
    private static final float SCALE = 1f / 16;
    private static final float EPSILON = 0.001f;
    private final ModelPig model = new ModelPig();
    private final ModelRenderer[] parts = {model.head, model.body, model.leg1, model.leg2, model.leg3, model.leg4};
    private final Matrix4f[] poses = new Matrix4f[parts.length];
    private final CapturedEntityGeometry[] meshes = new CapturedEntityGeometry[parts.length];
    private final ModelChest box = new ModelChest();
    private CapturedEntityGeometry baseMesh, lidMesh, knobMesh;
    private final Matrix4f chestPose = new Matrix4f();
    private EntityPig pig;
    private TileEntityChest chest;
    private float lid;
    private int matches, draws, chestDraws;
    private boolean chestMatch;
    private int frames, pigs, pigMissing, pigMismatch, chests, chestMissing, chestMismatch;

    EarlyEntityProbe() {
        for (int i = 0; i < poses.length; i++) poses[i] = new Matrix4f();
    }

    void reset() {
        pig = null;
        chest = null;
        matches = draws = chestDraws = 0;
        chestMatch = false;
    }

    void capture(World world, SceneCamera camera, float tick, WorldEntityCapture cache) {
        for (Object owner : world.loadedEntityList) {
            if (!(owner instanceof EntityPig p) || p.getClass() != EntityPig.class || p.isChild()
                    || p.getSaddled() || p.isRiding() || p.riddenByEntity != null || p.isInvisible()
                    || p.isDead || p.deathTime != 0 || p.hasCustomNameTag()) continue;
            float body = yaw(p.prevRenderYawOffset, p.renderYawOffset, tick);
            float head = yaw(p.prevRotationYawHead, p.rotationYawHead, tick);
            float swing = p.limbSwing - p.limbSwingAmount * (1 - tick);
            float amount = p.prevLimbSwingAmount + (p.limbSwingAmount - p.prevLimbSwingAmount) * tick;
            float pitch = p.prevRotationPitch + (p.rotationPitch - p.prevRotationPitch) * tick;
            model.setRotationAngles(swing, Math.min(1, amount), p.ticksExisted + tick, head - body, pitch, SCALE, p);
            var root = new Matrix4f().translation(
                    (float) (p.lastTickPosX + (p.posX - p.lastTickPosX) * tick - camera.originX()),
                    (float) (p.lastTickPosY + (p.posY - p.lastTickPosY) * tick),
                    (float) (p.lastTickPosZ + (p.posZ - p.lastTickPosZ) * tick - camera.originZ()))
                    .rotateY((float) Math.toRadians(180 - body)).scale(-1, -1, 1).translate(0, -1.5078125f, 0);
            for (int i = 0; i < parts.length; i++) {
                var part = parts[i];
                meshes[i] = cache.modelGeometry(part, SCALE);
                poses[i].set(root).translate(part.rotationPointX * SCALE, part.rotationPointY * SCALE,
                        part.rotationPointZ * SCALE).rotateZYX(part.rotateAngleZ, part.rotateAngleY, part.rotateAngleX);
            }
            pig = p;
            break;
        }
        for (Object owner : world.loadedTileEntityList) {
            if (!(owner instanceof TileEntityChest c) || c.getClass() != TileEntityChest.class || c.isInvalid()
                    || !c.adjacentChestChecked || c.adjacentChestXNeg != null || c.adjacentChestXPos != null
                    || c.adjacentChestZNeg != null || c.adjacentChestZPos != null || c.getBlockType() != Blocks.chest) continue;
            int facing = c.getBlockMetadata();
            if (facing < 2 || facing > 5) continue;
            int angle = switch (facing) { case 2 -> 180; case 3 -> 0; case 4 -> 90; default -> -90; };
            chestPose.translation(c.xCoord - camera.originX() + 0.5f, c.yCoord + 0.5f, c.zCoord - camera.originZ() + 0.5f)
                    .scale(1, -1, -1).rotateY((float) Math.toRadians(angle)).translate(-0.5f, -0.5f, -0.5f);
            lid = lidRotation(c.prevLidAngle, c.lidAngle, tick);
            baseMesh = cache.modelGeometry(box.chestBelow, SCALE);
            lidMesh = cache.modelGeometry(box.chestLid, SCALE);
            knobMesh = cache.modelGeometry(box.chestKnob, SCALE);
            chest = c;
            break;
        }
    }

    static float yaw(float previous, float current, float tick) {
        return previous + MathHelper.wrapAngleTo180_float(current - previous) * tick;
    }

    static float lidRotation(float previous, float current, float tick) {
        float closed = 1 - (previous + (current - previous) * tick);
        return -(1 - closed * closed * closed) * (float) Math.PI / 2;
    }

    void observe(Object owner, Matrix4fc pose, CapturedEntityGeometry geometry) {
        if (pig == null || owner != pig) return;
        draws++;
        for (int i = 0; i < poses.length; i++) {
            if ((matches & (1 << i)) == 0 && geometry.equals(meshes[i])
                    && poses[i].equals(pose, EPSILON)) {
                matches |= 1 << i;
                return;
            }
        }
    }

    void observeChest(Object owner, Matrix4fc pose, ModelChest actual, WorldEntityCapture cache) {
        if (chest == null || chest != owner) return;
        chestDraws++;
        chestMatch = chestPose.equals(pose, EPSILON) && Math.abs(actual.chestLid.rotateAngleX - lid) <= EPSILON
                && baseMesh != null && baseMesh.equals(cache.modelGeometry(actual.chestBelow, SCALE))
                && lidMesh != null && lidMesh.equals(cache.modelGeometry(actual.chestLid, SCALE))
                && knobMesh != null && knobMesh.equals(cache.modelGeometry(actual.chestKnob, SCALE));
    }

    void finish() {
        if (pig == null && chest == null) return;
        if (pig != null) {
            pigs++;
            if (draws == 0) pigMissing++;
            else if (draws != poses.length || matches != (1 << poses.length) - 1) pigMismatch++;
        }
        if (chest != null) {
            chests++;
            if (chestDraws == 0) chestMissing++;
            else if (chestDraws != 1 || !chestMatch) chestMismatch++;
        }
        if (++frames % 120 == 0) {
            RemixClient.LOG.info("Early pose probe pig={} missing={} mismatch={} chest={} missing={} mismatch={} lastMask={}",
                    pigs, pigMissing, pigMismatch, chests, chestMissing, chestMismatch, matches);
        }
        reset();
    }
}
