package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.WaterRapidMath;
import com.nvidia.rtxremix.core.WaterRapidMath.SpawnBudget;
import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.EntityFX;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.util.MathHelper;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;

import java.util.Random;

/**
 * Spawns procedural water-rapids foam, droplet, and mist particles around
 * flowing water and waterfalls, feeding straight into {@link WorldParticleCapture}.
 */
final class WaterRapidParticleSpawner {
    private static final int[] CARDINAL_X = {1, -1, 0, 0};
    private static final int[] CARDINAL_Z = {0, 0, 1, -1};
    private static final int SPAWN_BUDGET_PER_TICK = Math.max(0,
            Integer.getInteger("rtxremix.waterRapids.spawnBudgetPerTick", WaterRapidMath.DEFAULT_SPAWN_BUDGET_PER_TICK));

    private WorldClient budgetWorld;
    private long budgetWorldTime = Long.MIN_VALUE;
    private SpawnBudget tickBudget = new SpawnBudget(0);
    private final double[] flowScratch = new double[3];
    private int lastTickSpawned;
    private long totalSpawned;

    void tick(Minecraft client, boolean enabled) {
        lastTickSpawned = 0;
        if (!enabled || SPAWN_BUDGET_PER_TICK <= 0 || client == null || client.isGamePaused()
                || client.theWorld == null || client.thePlayer == null || client.effectRenderer == null) {
            return;
        }
        WorldClient world = client.theWorld;
        SpawnBudget budget = currentTickBudget(world);
        if (!budget.hasRemaining()) return;
        int centerX = MathHelper.floor_double(client.thePlayer.posX);
        int centerY = MathHelper.floor_double(client.thePlayer.posY);
        int centerZ = MathHelper.floor_double(client.thePlayer.posZ);
        Random random = world.rand;
        int before = budget.remaining();
        for (int i = 0; i < WaterRapidMath.NEAR_ATTEMPTS && budget.hasRemaining(); i++) {
            sample(world, client, centerX, centerY, centerZ, WaterRapidMath.NEAR_RADIUS, random, budget);
        }
        for (int i = 0; i < WaterRapidMath.FAR_ATTEMPTS && budget.hasRemaining(); i++) {
            sample(world, client, centerX, centerY, centerZ, WaterRapidMath.FAR_RADIUS, random, budget);
        }
        int spawned = before - budget.remaining();
        lastTickSpawned = spawned;
        totalSpawned += spawned;
    }

    int lastTickSpawned() { return lastTickSpawned; }

    long totalSpawned() { return totalSpawned; }

    void resetWorld() {
        budgetWorld = null;
        budgetWorldTime = Long.MIN_VALUE;
        tickBudget = new SpawnBudget(0);
        lastTickSpawned = 0;
        totalSpawned = 0;
    }

    private void sample(WorldClient world, Minecraft client,
            int centerX, int centerY, int centerZ, int radius, Random random, SpawnBudget budget) {
        int x = centerX + random.nextInt(radius) - random.nextInt(radius);
        int y = centerY + random.nextInt(radius) - random.nextInt(radius);
        int z = centerZ + random.nextInt(radius) - random.nextInt(radius);
        if (y < 1 || y >= 255) return;

        Block block = world.getBlock(x, y, z);
        if (!isWaterBlock(block)) return;
        int meta = world.getBlockMetadata(x, y, z);
        if (meta == 0) return; // Still water source

        computeFlow(world, x, y, z, meta, flowScratch);
        double fx = flowScratch[0];
        double fy = flowScratch[1];
        double fz = flowScratch[2];
        boolean fallingMeta = (meta & 8) != 0;
        boolean waterBelow = isWaterBlock(world.getBlock(x, y - 1, z));
        boolean verticalColumn = WaterRapidMath.isVerticalColumn(fallingMeta, waterBelow, fx, fz);
        double flowLenSq = fx * fx + fy * fy + fz * fz;
        if (!verticalColumn && flowLenSq < WaterRapidMath.MIN_FLOW_SPEED_SQUARED) return;

        double dirX, dirY, dirZ;
        if (verticalColumn) {
            dirX = 0.0;
            dirY = -1.0;
            dirZ = 0.0;
        } else {
            double invLen = 1.0 / Math.sqrt(flowLenSq);
            dirX = fx * invLen;
            dirY = fy * invLen;
            dirZ = fz * invLen;
        }
        boolean falling = verticalColumn || dirY < -0.35;
        float[] color = foamColor(world, block, x, y, z);
        int particleCount = WaterRapidMath.foamBurstCount(verticalColumn, falling, random.nextInt(2));
        for (int i = 0; i < particleCount && budget.hasRemaining(); i++) {
            emitParticle(world, client, x, y, z, meta, dirX, dirY, dirZ, falling, verticalColumn, color, random, budget);
        }
        if (!budget.hasRemaining()) return;

        if (verticalColumn) {
            emitVerticalColumnImpactMist(client, world, x, y, z, random, budget);
        } else {
            double horizLenSq = fx * fx + fz * fz;
            if (horizLenSq >= WaterRapidMath.MIN_HORIZONTAL_FLOW_SQUARED) {
                double horizLen = Math.sqrt(horizLenSq);
                int dx = WaterRapidMath.downstreamOffset(fx, horizLen);
                int dz = WaterRapidMath.downstreamOffset(fz, horizLen);
                int ix = x + dx;
                int iy = y - 1;
                int iz = z + dz;
                if (iy >= 0 && isWaterBlock(world.getBlock(ix, iy, iz))) {
                    int mistCount = falling ? 12 + random.nextInt(9) : 6 + random.nextInt(7);
                    double ndx = fx / horizLen;
                    double ndz = fz / horizLen;
                    for (int i = 0; i < mistCount && budget.hasRemaining(); i++) {
                        emitMist(client, world, x, z, ix, iy, iz, ndx, ndz, random, budget);
                    }
                }
            }
        }
    }

    private void emitParticle(WorldClient world, Minecraft client, int x, int y, int z, int meta,
            double dirX, double dirY, double dirZ, boolean falling, boolean verticalColumn,
            float[] color, Random random, SpawnBudget budget) {
        double radialX = 0.0;
        double radialZ = 0.0;
        double spawnX;
        double spawnZ;
        if (verticalColumn) {
            double angle = random.nextDouble() * Math.PI * 2.0;
            radialX = Math.cos(angle);
            radialZ = Math.sin(angle);
            double radius = WaterRapidMath.VERTICAL_COLUMN_SURFACE_RADIUS + random.nextDouble() * 0.16;
            spawnX = x + 0.5 + radialX * radius;
            spawnZ = z + 0.5 + radialZ * radius;
        } else {
            spawnX = WaterRapidMath.spawnCoord(x, dirX, random.nextDouble());
            spawnZ = WaterRapidMath.spawnCoord(z, dirZ, random.nextDouble());
        }
        double spawnY = spawnY(world, x, y, z, meta, random);

        double sideX = -dirZ;
        double sideZ = dirX;
        double sideJitter = (random.nextDouble() - 0.5) * WaterRapidMath.JITTER_SPEED;
        double verticalJitter = (random.nextDouble() - 0.25) * WaterRapidMath.JITTER_SPEED;
        double speed = falling ? WaterRapidMath.VERTICAL_BASE_SPEED : WaterRapidMath.BASE_SPEED;
        double vx = dirX * speed + sideX * sideJitter + radialX * WaterRapidMath.VERTICAL_COLUMN_OUTWARD_SPEED;
        double vy = dirY * speed + verticalJitter;
        double vz = dirZ * speed + sideZ * sideJitter + radialZ * WaterRapidMath.VERTICAL_COLUMN_OUTWARD_SPEED;
        if (falling) {
            vy = Math.min(vy, -WaterRapidMath.VERTICAL_DOWNWARD_SPEED - random.nextDouble() * 0.12);
        }

        if (budget.consume()) {
            var foam = new RapidFoamFX(world, spawnX, spawnY, spawnZ, vx, vy, vz);
            foam.setRBGColorF(color[0], color[1], color[2]);
            client.effectRenderer.addEffect(foam);
        }
        int dotCount = WaterRapidMath.dotCountPerFoam(falling);
        for (int i = 0; i < dotCount && budget.hasRemaining(); i++) {
            if (!budget.consume()) break;
            double dotX = spawnX + (random.nextDouble() - 0.5) * 0.18;
            double dotY = spawnY - 0.05 + random.nextDouble() * 0.16;
            double dotZ = spawnZ + (random.nextDouble() - 0.5) * 0.18;
            var dot = new RapidFoamDotFX(world, dotX, dotY, dotZ, vx * 0.85, vy * 0.9, vz * 0.85);
            dot.setRBGColorF(color[0], color[1], color[2]);
            client.effectRenderer.addEffect(dot);
        }
    }

    private void emitVerticalColumnImpactMist(Minecraft client, WorldClient world,
            int x, int y, int z, Random random, SpawnBudget budget) {
        if (!isWaterBlock(world.getBlock(x, y - 1, z)) || (world.getBlockMetadata(x, y - 1, z) & 8) != 0) {
            return;
        }
        for (int i = 0; i < CARDINAL_X.length && budget.hasRemaining(); i++) {
            int dx = CARDINAL_X[i];
            int dz = CARDINAL_Z[i];
            int ix = x + dx;
            int iz = z + dz;
            if (!isWaterBlock(world.getBlock(ix, y, iz)) || (world.getBlockMetadata(ix, y, iz) & 8) != 0) {
                continue;
            }
            int mistCount = 6 + random.nextInt(7);
            for (int j = 0; j < mistCount && budget.hasRemaining(); j++) {
                emitMist(client, world, x, z, ix, y, iz, dx, dz, random, budget);
            }
        }
    }

    private void emitMist(Minecraft client, WorldClient world, int x, int z,
            int impactX, int impactY, int impactZ, double dirX, double dirZ, Random random, SpawnBudget budget) {
        if (!budget.consume()) return;
        double sideX = -dirZ;
        double sideZ = dirX;
        double downstream = 0.62 + random.nextDouble() * 0.28;
        double side = (random.nextDouble() - 0.5) * 0.95;
        double px = x + 0.5 + dirX * downstream + sideX * side;
        double py = impactY + waterHeight(world.getBlockMetadata(impactX, impactY, impactZ))
                + 0.05 + random.nextDouble() * 0.35;
        double pz = z + 0.5 + dirZ * downstream + sideZ * side;
        double speed = 0.012 + random.nextDouble() * 0.018;
        double vx = dirX * speed + sideX * (random.nextDouble() - 0.5) * 0.012;
        double vy = 0.018 + random.nextDouble() * 0.025;
        double vz = dirZ * speed + sideZ * (random.nextDouble() - 0.5) * 0.012;
        client.effectRenderer.addEffect(new RapidMistFX(world, px, py, pz, vx, vy, vz));
    }

    private static double spawnY(WorldClient world, int x, int y, int z, int meta, Random random) {
        if (!isWaterBlock(world.getBlock(x, y + 1, z))) {
            return y + waterHeight(meta) + 0.025;
        }
        return y + 0.15 + random.nextDouble() * 0.7;
    }

    private static double waterHeight(int meta) {
        return 1.0 - BlockLiquid.getLiquidHeightPercent(meta);
    }

    private static float[] foamColor(WorldClient world, Block block, int x, int y, int z) {
        int rgb = block.colorMultiplier(world, x, y, z);
        if (rgb == 0xFFFFFF || rgb == 0) rgb = WaterRapidMath.DEFAULT_WATER_COLOR_RGB;
        return WaterRapidMath.foamColorFromRgb(rgb);
    }

    private static boolean isWaterBlock(Block block) {
        return block instanceof BlockLiquid && block.getMaterial() == Material.water;
    }

    private static int effectiveFlowDecay(IBlockAccess world, int x, int y, int z) {
        Block block = world.getBlock(x, y, z);
        if (!isWaterBlock(block)) return -1;
        int meta = world.getBlockMetadata(x, y, z);
        return meta >= 8 ? 0 : meta;
    }

    static void computeFlow(IBlockAccess world, int x, int y, int z, int meta, double[] out) {
        double vx = 0.0;
        double vy = 0.0;
        double vz = 0.0;
        int decay = meta >= 8 ? 0 : meta;
        for (int side = 0; side < 4; side++) {
            int nx = x + CARDINAL_X[side];
            int nz = z + CARDINAL_Z[side];
            int nDecay = effectiveFlowDecay(world, nx, y, nz);
            if (nDecay < 0) {
                if (!world.getBlock(nx, y, nz).getMaterial().blocksMovement()) {
                    nDecay = effectiveFlowDecay(world, nx, y - 1, nz);
                    if (nDecay >= 0) {
                        int delta = nDecay - (decay - 8);
                        vx += CARDINAL_X[side] * delta;
                        vz += CARDINAL_Z[side] * delta;
                    }
                }
            } else {
                int delta = nDecay - decay;
                vx += CARDINAL_X[side] * delta;
                vz += CARDINAL_Z[side] * delta;
            }
        }
        if (meta >= 8) {
            boolean touchesWall = false;
            for (int side = 0; side < 4; side++) {
                int nx = x + CARDINAL_X[side];
                int nz = z + CARDINAL_Z[side];
                if (world.getBlock(nx, y, nz).getMaterial().blocksMovement()
                        || world.getBlock(nx, y + 1, nz).getMaterial().blocksMovement()) {
                    touchesWall = true;
                    break;
                }
            }
            if (touchesWall) {
                double len = Math.sqrt(vx * vx + vz * vz);
                if (len > 1e-6) {
                    vx /= len;
                    vz /= len;
                }
                vy -= 6.0;
            }
        }
        double totalLen = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (totalLen > 1e-6) {
            out[0] = vx / totalLen;
            out[1] = vy / totalLen;
            out[2] = vz / totalLen;
        } else {
            out[0] = out[1] = out[2] = 0.0;
        }
    }

    private SpawnBudget currentTickBudget(WorldClient world) {
        long time = world.getTotalWorldTime();
        if (world != budgetWorld || time != budgetWorldTime) {
            budgetWorld = world;
            budgetWorldTime = time;
            tickBudget = new SpawnBudget(SPAWN_BUDGET_PER_TICK);
        }
        return tickBudget;
    }

    /**
     * Extends vanilla {@link EntityFX} without overriding {@code renderParticle}, so
     * {@link WorldParticleCapture} automatically renders it as a native RTX particle.
     */
    private static final class RapidFoamFX extends EntityFX {
        RapidFoamFX(World world, double x, double y, double z, double vx, double vy, double vz) {
            super(world, x, y, z, 0.0, 0.0, 0.0);
            this.setParticleTextureIndex(19 + this.rand.nextInt(4)); // vanilla splash sprites
            this.setSize(0.015f, 0.015f);
            this.particleScale *= this.rand.nextFloat() * 0.45f + 0.35f;
            this.particleMaxAge = 14 + this.rand.nextInt(22);
            this.particleGravity = 1.25f;
            this.noClip = false;
            this.motionX = vx;
            this.motionY = vy;
            this.motionZ = vz;
        }

        @Override
        public void onUpdate() {
            this.prevPosX = this.posX;
            this.prevPosY = this.posY;
            this.prevPosZ = this.posZ;
            if (this.particleAge++ >= this.particleMaxAge) {
                this.setDead();
                return;
            }
            this.motionY -= 0.04 * this.particleGravity;
            this.moveEntity(this.motionX, this.motionY, this.motionZ);
            this.motionX *= 0.95;
            this.motionY *= 0.95;
            this.motionZ *= 0.95;
            if (this.onGround && this.rand.nextFloat() < 0.35f) {
                this.setDead();
            }
        }
    }

    private static final class RapidFoamDotFX extends EntityFX {
        RapidFoamDotFX(World world, double x, double y, double z, double vx, double vy, double vz) {
            super(world, x, y, z, 0.0, 0.0, 0.0);
            this.setParticleTextureIndex(19);
            this.setSize(0.01f, 0.01f);
            this.particleScale *= this.rand.nextFloat() * 0.25f + 0.18f;
            this.particleMaxAge = 16 + this.rand.nextInt(24);
            this.particleGravity = 1.15f;
            this.noClip = false;
            this.motionX = vx;
            this.motionY = vy;
            this.motionZ = vz;
        }

        @Override
        public void onUpdate() {
            this.prevPosX = this.posX;
            this.prevPosY = this.posY;
            this.prevPosZ = this.posZ;
            if (this.particleAge++ >= this.particleMaxAge) {
                this.setDead();
                return;
            }
            this.motionY -= 0.04 * this.particleGravity;
            this.moveEntity(this.motionX, this.motionY, this.motionZ);
            this.motionX *= 0.94;
            this.motionY *= 0.94;
            this.motionZ *= 0.94;
        }
    }

    private static final class RapidMistFX extends EntityFX {
        RapidMistFX(World world, double x, double y, double z, double vx, double vy, double vz) {
            super(world, x, y, z, 0.0, 0.0, 0.0);
            this.setParticleTextureIndex(this.rand.nextInt(4)); // soft puff sprites
            this.setSize(0.05f, 0.05f);
            this.particleScale *= this.rand.nextFloat() * 0.42f + 0.32f;
            this.particleMaxAge = 18 + this.rand.nextInt(19);
            this.particleGravity = -0.012f;
            this.noClip = true;
            this.motionX = vx;
            this.motionY = vy;
            this.motionZ = vz;
            this.setRBGColorF(0.62f, 0.68f, 0.72f);
            this.setAlphaF(0.28f);
        }

        @Override
        public void onUpdate() {
            this.prevPosX = this.posX;
            this.prevPosY = this.posY;
            this.prevPosZ = this.posZ;
            if (this.particleAge++ >= this.particleMaxAge) {
                this.setDead();
                return;
            }
            this.motionY -= 0.04 * this.particleGravity;
            this.posX += this.motionX;
            this.posY += this.motionY;
            this.posZ += this.motionZ;
            this.motionX *= 0.82;
            this.motionY *= 0.82;
            this.motionZ *= 0.82;
            float life = (float) this.particleAge / (float) this.particleMaxAge;
            this.particleScale *= 1.002f;
            this.setAlphaF(0.28f * (1.0f - life));
        }
    }
}
