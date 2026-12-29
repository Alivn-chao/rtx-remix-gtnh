package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.ParticleTintPolicy;
import net.minecraft.client.particle.EntityFX;
import net.minecraft.client.particle.EntityFlameFX;
import net.minecraft.client.particle.EntitySmokeFX;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.world.World;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

class WorldParticleCaptureTest {
    private static final class ModSubclassedSmoke extends EntitySmokeFX {
        ModSubclassedSmoke(World world) {
            super(world, 0, 0, 0, 0, 0, 0);
        }
    }

    private static final class ModCustomRenderParticle extends EntityFX {
        ModCustomRenderParticle(World world) {
            super(world, 0, 0, 0);
        }

        @Override
        public void renderParticle(Tessellator tessellator, float partialTicks,
                float rx, float rxz, float rz, float ryz, float rxy) {
            tessellator.draw();
        }
    }

    @Test
    void classifiesVanillaAndInheritedParticlesAsEligibleAndCustomOverridesAsHostFallback() {
        assertTrue(WorldParticleCapture.hasStandardRenderParticle(EntityFX.class));
        assertTrue(WorldParticleCapture.hasStandardRenderParticle(EntitySmokeFX.class));
        assertTrue(WorldParticleCapture.hasStandardRenderParticle(EntityFlameFX.class));
        assertTrue(WorldParticleCapture.hasStandardRenderParticle(ModSubclassedSmoke.class));
        assertFalse(WorldParticleCapture.hasStandardRenderParticle(ModCustomRenderParticle.class));
    }

    @Test
    void proceduralEmissionMarksOnlyFlameAndLavaCells() {
        int size = 128; // 8x8 per cell in 16x16 grid
        ByteBuffer albedo = ByteBuffer.allocate(size * size * 4);
        ByteBuffer emissive = ByteBuffer.allocate(size * size * 4);
        // Fill whole atlas opaque orange
        for (int i = 0; i < size * size; i++) {
            albedo.put(i * 4, (byte) 255);
            albedo.put(i * 4 + 1, (byte) 160);
            albedo.put(i * 4 + 2, (byte) 40);
            albedo.put(i * 4 + 3, (byte) 255);
        }
        assertTrue(WorldParticleCapture.buildProceduralParticleEmission(albedo, emissive, size, size));

        // Cell (0,0) smoke must stay non-emissive
        int smokeIdx = (2 * size + 2) * 4;
        assertEquals(0, emissive.get(smokeIdx) & 0xFF);
        // Cell (0,3) flame (y=24..31, x=0..7) must be emissive
        int flameIdx = ((3 * 8 + 2) * size + 2) * 4;
        assertEquals(255, emissive.get(flameIdx) & 0xFF);
        // Cell (1,3) lava (y=24..31, x=8..15) must be emissive
        int lavaIdx = ((3 * 8 + 2) * size + (8 + 2)) * 4;
        assertEquals(255, emissive.get(lavaIdx) & 0xFF);
        // Cell (2,3) unrelated must stay non-emissive
        int otherIdx = ((3 * 8 + 2) * size + (16 + 2)) * 4;
        assertEquals(0, emissive.get(otherIdx) & 0xFF);
    }

    @Test
    void collectorCapturesQuadsAndAbortsOnDrawOrNonQuad() {
        var collector = new WorldParticleCapture.ParticleQuadCollector();
        collector.beginParticle();
        collector.setColorRGBA_F(0.2f, 0.2f, 0.2f, 0.8f);
        collector.addVertexWithUV(0, 0, 0, 0.0, 0.25);
        collector.addVertexWithUV(1, 0, 0, 0.0625, 0.25);
        collector.addVertexWithUV(1, 1, 0, 0.0625, 0.1875);
        collector.addVertexWithUV(0, 1, 0, 0.0, 0.1875);
        assertFalse(collector.aborted);
        assertEquals(4, collector.vertexCount);
        assertEquals(0.2f, collector.lastR, 1e-5f);
        assertEquals(0.8f, collector.lastA, 1e-5f);

        // Calling draw() aborts back to host safely
        collector.draw();
        assertTrue(collector.aborted);

        // Soot grey constant matches upstream
        assertEquals(0.04f, ParticleTintPolicy.SOOT_GREY, 1e-6f);
    }
}
