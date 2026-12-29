package com.nvidia.rtxremix.gtnh.terrain;

import com.gtnewhorizons.angelica.dynamiclights.DynamicLights;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.core.FirstPersonShadowModelPlacement;
import com.nvidia.rtxremix.core.HeldLightPolicy;
import com.nvidia.rtxremix.core.ModHeldLightCatalog;
import com.nvidia.rtxremix.core.RemixLightStore;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.WetSurfaceMath;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.mixin.LightningBoltAccessor;
import net.minecraft.block.Block;
import net.minecraft.block.BlockTorch;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.effect.EntityLightningBolt;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.item.EntityMinecartFurnace;
import net.minecraft.entity.monster.EntityBlaze;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.projectile.EntityFireball;
import net.minecraft.entity.projectile.EntityWitherSkull;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.Function;

/** Collects client-side emitters for the current native submission. */
final class EntityLights {
    private static final int MAX_ENTITY_LIGHTS = 64;
    private static final double ENTITY_RANGE_SQUARED = 48 * 48;
    private static final double EFFECT_RANGE_SQUARED = 192 * 192;
    private static final int MAX_EXPLOSIONS = 16;
    private static final int FLASH_TICKS = 4;
    private static final Spectrum FLAME = new Spectrum(BlockLightColor.WARM, 0.20f, 350f);
    private static final Spectrum BLAZE = new Spectrum(BlockLightColor.WARM, 0.18f, 160f);
    private static final Spectrum FURNACE = new Spectrum(BlockLightColor.WARM, 0.15f, 240f);
    private static final Spectrum LIGHTNING = new Spectrum(
            new BlockLightColor(WetSurfaceMath.BOLT_TINT_R, WetSurfaceMath.BOLT_TINT_G, WetSurfaceMath.BOLT_TINT_B),
            WetSurfaceMath.BOLT_LIGHT_RADIUS, WetSurfaceMath.BOLT_RADIANCE);
    private static final Spectrum LIGHTNING_CLOUD = new Spectrum(
            new BlockLightColor(WetSurfaceMath.BOLT_TINT_R, WetSurfaceMath.BOLT_TINT_G, WetSurfaceMath.BOLT_TINT_B),
            WetSurfaceMath.CLOUD_LIGHT_RADIUS,
            WetSurfaceMath.BOLT_RADIANCE * WetSurfaceMath.CLOUD_LIGHT_RADIANCE_SCALE);
    private static final Slot[] LIGHTNING_SLOTS = {Slot.LIGHTNING, Slot.LIGHTNING_MID, Slot.LIGHTNING_HIGH};
    private static final Comparator<Candidate> NEAREST = Comparator.comparingDouble(Candidate::distanceSquared)
            .thenComparingInt(candidate -> candidate.key().entityId())
            .thenComparing(candidate -> candidate.key().slot());

    private final RetainedLightRegistry<Object, Placement> active;
    private final Map<Object, Placement> selected = new HashMap<>();
    private final ArrayList<Candidate> candidates = new ArrayList<>();
    private final ArrayDeque<Flash> flashes = new ArrayDeque<>();
    private final ArrayList<FirstPersonShadowModelPlacement.LightConstraint> firstPersonLights = new ArrayList<>(2);
    private final java.util.HashSet<Integer> lightOwnerEntityIds = new java.util.HashSet<>();
    private final Function<EntityPlayer, ItemStack> offhandReader;
    private boolean angelicaItemLights;

    EntityLights(RemixLightStore lights) {
        this(lights, OffhandAccess::getOffhandItem, RemixClient.angelicaLoaded());
    }

    EntityLights(RemixLightStore lights, Function<EntityPlayer, ItemStack> offhandReader, boolean angelicaItemLights) {
        this.offhandReader = offhandReader;
        this.angelicaItemLights = angelicaItemLights;
        active = lights == null ? null : lights.registry(Placement::describe);
    }

    void draw(Minecraft game, SceneCamera camera, float tickDelta, AtlasMaterials atlas) {
        var world = game.theWorld;
        selected.clear();
        candidates.clear();
        firstPersonLights.clear();
        lightOwnerEntityIds.clear();
        if (game.thePlayer != null) collect(game.thePlayer, game, camera, tickDelta, atlas);
        for (Object entry : world.loadedEntityList) {
            if (entry instanceof Entity entity && entity != game.thePlayer) {
                collect(entity, game, camera, tickDelta, atlas);
            }
        }
        if (candidates.size() > MAX_ENTITY_LIGHTS) candidates.sort(NEAREST);
        for (int i = 0; i < Math.min(MAX_ENTITY_LIGHTS, candidates.size()); i++) {
            var candidate = candidates.get(i);
            selected.put(candidate.key(), candidate.placement());
        }
        for (Object key : selected.keySet()) {
            if (key instanceof Key entityKey) lightOwnerEntityIds.add(entityKey.entityId());
        }
        for (Object entry : world.weatherEffects) {
            if (entry instanceof EntityLightningBolt bolt && !bolt.isDead
                    && ((LightningBoltAccessor) bolt).rtxremix$getLightningState() >= 0) {
                var basePos = new Point(bolt.posX, bolt.posY + 12, bolt.posZ);
                if (basePos.distanceSquared(camera) <= EFFECT_RANGE_SQUARED) {
                    for (int h = 0; h < WetSurfaceMath.BOLT_LIGHT_HEIGHTS.length; h++) {
                        var pos = new Point(bolt.posX, bolt.posY + WetSurfaceMath.BOLT_LIGHT_HEIGHTS[h], bolt.posZ);
                        selected.put(new Key(bolt.getEntityId(), LIGHTNING_SLOTS[h]),
                                place(pos, LIGHTNING, camera, WetSurfaceMath.BOLT_VOLUMETRIC_SCALE));
                    }
                    float cloudBase = world.provider != null ? world.provider.getCloudHeight() : 128f;
                    if (Float.isFinite(cloudBase) && cloudBase > bolt.posY + 64f) {
                        var cloudPos = new Point(bolt.posX, cloudBase - WetSurfaceMath.CLOUD_LIGHT_BELOW_BASE, bolt.posZ);
                        selected.put(new Key(bolt.getEntityId(), Slot.LIGHTNING_CLOUD),
                                place(cloudPos, LIGHTNING_CLOUD, camera, WetSurfaceMath.BOLT_VOLUMETRIC_SCALE));
                    }
                }
            }
        }
        for (Iterator<Flash> iterator = flashes.iterator(); iterator.hasNext();) {
            var flash = iterator.next();
            double age = world.getTotalWorldTime() - flash.tick() + (double) tickDelta;
            if (flash.world() != world || age >= FLASH_TICKS) {
                iterator.remove();
            } else if (flash.position().distanceSquared(camera) <= EFFECT_RANGE_SQUARED) {
                float fade = 1f - (float) Math.max(0, age) / FLASH_TICKS;
                var spectrum = new Spectrum(BlockLightColor.WARM, 0.20f * flash.strength(), 600f * fade * fade);
                selected.put(flash, place(flash.position(), spectrum, camera, 0.25f));
            }
        }
        if (selected.isEmpty() && activeCount() == 0) return;
        if (active != null) {
            active.reconcile(selected);
            active.drawAll();
        }
    }

    private void collect(Entity entity, Minecraft game, SceneCamera camera, float tickDelta, AtlasMaterials atlas) {
        if (entity.isDead || entity.worldObj != game.theWorld) return;
        double bx = interpolate(entity.lastTickPosX, entity.posX, tickDelta);
        double by = interpolate(entity.lastTickPosY, entity.posY, tickDelta) + entity.boundingBox.minY - entity.posY;
        double bz = interpolate(entity.lastTickPosZ, entity.posZ, tickDelta);
        double dx = bx - camera.eyeX(), dy = by - camera.eyeY(), dz = bz - camera.eyeZ();
        double distance = dx * dx + dy * dy + dz * dz;
        if (distance > ENTITY_RANGE_SQUARED) return;

        Point base = null;
        if (entity instanceof EntityLivingBase living) {
            boolean localPlayer = living == game.thePlayer;
            boolean firstPerson = localPlayer && living == game.renderViewEntity
                    && game.gameSettings.thirdPersonView == 0;
            var mainStack = living.getHeldItem();
            var offhandStack = living instanceof EntityPlayer player ? readOffhandItem(player) : null;
            if (!firstPerson && (mainStack != null || offhandStack != null)) base = new Point(bx, by, bz);
            collectHands(entity.getEntityId(), localPlayer, firstPerson, living, mainStack, offhandStack,
                    game.theWorld, camera, tickDelta, distance, base, atlas);
        }

        Spectrum body = null;
        double height = entity.height * 0.62;
        if (entity instanceof EntityItem item) {
            body = itemLight(item.getEntityItem(), atlas);
            height = MathHelper.sin((item.age + tickDelta) / 10f + item.hoverStart) * 0.1 + 0.2;
        } else if (entity instanceof EntityBlaze) {
            body = entity.isBurning() ? FLAME : BLAZE;
        } else if (entity instanceof EntityFireball && !(entity instanceof EntityWitherSkull)) {
            body = FLAME;
        } else if (entity instanceof EntityMinecartFurnace cart
                && ((FurnaceMinecartPower) cart).rtxremix$isPowered()) {
            body = FURNACE;
            height = entity.height + 0.12;
        }
        if (body == null && entity.isBurning()) body = FLAME;
        if (body != null) {
            var key = new Key(entity.getEntityId(), Slot.ENTITY);
            var point = new Point(bx, by + height, bz);
            candidates.add(new Candidate(key, place(point, body, camera, 0.3f), distance));
        }
    }

    void collectHands(int entityId, boolean localPlayer, boolean firstPerson, EntityLivingBase living,
            ItemStack mainStack, ItemStack offhandStack, World world, SceneCamera camera, float tickDelta,
            double distance, Point base, AtlasMaterials atlas) {
        // Guard against Backhand temporarily pointing currentItem at the offhand slot during an offhand use.
        if (offhandStack != null && offhandStack == mainStack) mainStack = null;
        if (isHeldItemLit(living, localPlayer, mainStack)) {
            var held = itemLight(mainStack, atlas);
            if (held != null) {
                submitHand(entityId, localPlayer, firstPerson, living, world, camera, tickDelta, distance, base, false, held);
            }
        }
        if (isHeldItemLit(living, localPlayer, offhandStack)) {
            var offhand = itemLight(offhandStack, atlas);
            if (offhand != null) {
                submitHand(entityId, localPlayer, firstPerson, living, world, camera, tickDelta, distance, base, true, offhand);
            }
        }
    }

    public static boolean isOpenFlame(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() == null) return false;
        var item = stack.getItem();
        var block = item instanceof ItemBlock itemBlock ? itemBlock.field_150939_a : Block.getBlockFromItem(item);
        if (block instanceof BlockTorch && block != Blocks.redstone_torch && block.getLightValue() > 0) return true;
        String id = registryName(item, block);
        return ModHeldLightCatalog.isModOpenFlame(id, stack.getItemDamage());
    }

    private static String registryName(Item item, Block block) {
        if (block != null && block != Blocks.air && Block.blockRegistry != null) {
            String name = Block.blockRegistry.getNameForObject(block);
            if (name != null) return name;
        }
        if (item != null && Item.itemRegistry != null) {
            return Item.itemRegistry.getNameForObject(item);
        }
        return null;
    }

    public static boolean isHolderSubmerged(EntityLivingBase living) {
        return living != null && living.isInsideOfMaterial(Material.water);
    }

    public static boolean isHeldItemLit(EntityLivingBase living, boolean localPlayer, ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() == null) return false;
        return HeldLightPolicy.isLit(localPlayer, isOpenFlame(stack), isHolderSubmerged(living));
    }

    public static boolean isDousedHeldItem(EntityLivingBase living, boolean localPlayer, ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() == null) return false;
        return !isHeldItemLit(living, localPlayer, stack);
    }

    private void submitHand(int entityId, boolean localPlayer, boolean firstPerson, EntityLivingBase living,
            World world, SceneCamera camera, float tickDelta, double distance, Point base, boolean offhand,
            Spectrum spectrum) {
        var key = new Key(entityId, offhand ? Slot.OFFHAND : Slot.HELD);
        var point = firstPerson ? firstPersonHand(world, camera, spectrum.radius(), offhand)
                : worldHand(living, base, tickDelta, offhand);
        if (firstPerson) {
            firstPersonLights.add(new FirstPersonShadowModelPlacement.LightConstraint(
                    new FirstPersonShadowModelPlacement.Vec3d(point.x(), point.y(), point.z()),
                    spectrum.radius()));
        }
        var placement = place(point, spectrum, camera, firstPerson ? 0f : 0.3f);
        if (localPlayer) selected.put(key, placement);
        else candidates.add(new Candidate(key, placement, distance));
    }

    private ItemStack readOffhandItem(EntityPlayer player) {
        return offhandReader == null ? null : offhandReader.apply(player);
    }

    public static ItemStack readPlayerOffhand(EntityPlayer player) {
        return OffhandAccess.getOffhandItem(player);
    }

    private Spectrum itemLight(ItemStack stack, AtlasMaterials atlas) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() == null) return null;
        var item = stack.getItem();
        if (item == Items.lava_bucket) return new Spectrum(BlockLightColor.WARM, 0.18f, 375f);
        if (item == Items.glowstone_dust) {
            return new Spectrum(BlockLightColor.fromSrgb(0xffcc70), 0.13f, 225f);
        }
        var block = item instanceof ItemBlock itemBlock ? itemBlock.field_150939_a : Block.getBlockFromItem(item);
        float heldScale = BlockLightIntensityControls.get(BlockLightIntensityControls.Category.HELD);
        if (heldScale <= 0f) return null;
        if (block != null && block != Blocks.air) {
            int meta = item.getMetadata(stack.getItemDamage());
            var customRule = BlockLightRuleManager.resolveItem(block, meta, atlas);
            if (customRule != null) {
                return new Spectrum(customRule.color(), customRule.radius(), customRule.radiance() * heldScale);
            }
        }
        var modSpec = ModHeldLightCatalog.lookup(registryName(item, block), stack.getItemDamage());
        if (modSpec != null) {
            return new Spectrum(new BlockLightColor(modSpec.r(), modSpec.g(), modSpec.b()),
                    modSpec.radius(), modSpec.radiance() * heldScale);
        }
        int level = itemLuminance(stack, block);
        BlockLightColor color = null;
        if (block != null && block != Blocks.air) {
            int meta = item.getMetadata(stack.getItemDamage());
            var kind = ModLampColors.kind(block);
            if (kind == ModLampColors.Kind.GREEN_SCREEN || kind == ModLampColors.Kind.COLORED_REDSTONE) {
                int tint = block.getRenderColor(meta & 15);
                if ((tint & 0xffffff) == 0) return null;
                color = BlockLightColor.fromSrgb(tint);
                if (level <= 0 && !angelicaItemLights && kind == ModLampColors.Kind.GREEN_SCREEN) {
                    level = Math.round((((tint >>> 16) & 255) + ((tint >>> 8) & 255) + (tint & 255)) / 51f);
                }
            } else if (block == Blocks.torch) {
                color = BlockLightColor.WARM;
            } else if (block == Blocks.redstone_torch) {
                color = BlockLightColor.REDSTONE;
            }
            if (level > 0 && color == null && atlas != null) color = atlas.lightColor(block, meta);
        }
        if (level <= 0) return null;
        boolean torch = block instanceof BlockTorch;
        return new Spectrum(color == null ? BlockLightColor.NEUTRAL : color, torch ? 0.08f : 0.18f,
                Math.min(level, 15) * (torch ? 112.5f : 25f) * heldScale);
    }

    private int itemLuminance(ItemStack stack, Block block) {
        if (angelicaItemLights) {
            try {
                // This only evaluates the item and its metadata. It does not register a host light.
                return DynamicLights.getLuminanceFromItemStack(stack);
            } catch (LinkageError unavailable) {
                angelicaItemLights = false;
            }
        }
        return block == null ? 0 : block.getLightValue();
    }

    static Point firstPersonHand(World world, SceneCamera camera, float radius, boolean offhand) {
        var view = camera.parameters();
        double side = offhand ? -0.23 : 0.23;
        double dx = view.forward.x * 0.43 + view.right.x * side - view.up.x * 0.17;
        double dy = view.forward.y * 0.43 + view.right.y * side - view.up.y * 0.17;
        double dz = view.forward.z * 0.43 + view.right.z * side - view.up.z * 0.17;
        var eye = Vec3.createVectorHelper(camera.eyeX(), camera.eyeY(), camera.eyeZ());
        var end = eye.addVector(dx, dy, dz);
        var hit = world == null ? null : world.func_147447_a(eye, end, false, true, false);
        double scale = hit == null ? 1 : Math.max(0, (hit.hitVec.distanceTo(
                Vec3.createVectorHelper(camera.eyeX(), camera.eyeY(), camera.eyeZ())) - radius)
                / Math.sqrt(dx * dx + dy * dy + dz * dz));
        return new Point(camera.eyeX() + dx * scale, camera.eyeY() + dy * scale, camera.eyeZ() + dz * scale);
    }

    static Point worldHand(EntityLivingBase entity, Point base, float tickDelta, boolean offhand) {
        float yawChange = MathHelper.wrapAngleTo180_float(entity.renderYawOffset - entity.prevRenderYawOffset);
        double yaw = Math.toRadians(entity.prevRenderYawOffset + yawChange * tickDelta);
        double sin = Math.sin(yaw);
        double cos = Math.cos(yaw);
        double side = entity.width * (offhand ? -0.53 : 0.53);
        return new Point(base.x() - cos * side - sin * 0.25, base.y() + entity.height * 0.65,
                base.z() - sin * side + cos * 0.25);
    }

    void explosion(World world, double x, double y, double z, float strength) {
        if (!Float.isFinite(strength) || strength <= 0 || !Double.isFinite(x)
                || !Double.isFinite(y) || !Double.isFinite(z)) return;
        if (flashes.size() == MAX_EXPLOSIONS) flashes.removeFirst();
        flashes.addLast(new Flash(world, world.getTotalWorldTime(), new Point(x, y + 0.45, z),
                Math.min(8f, strength)));
    }

    void reset() {
        // The scene clears native assets before calling TerrainScene.resetHostState.
        selected.clear();
        candidates.clear();
        flashes.clear();
        firstPersonLights.clear();
        lightOwnerEntityIds.clear();
    }

    boolean ownsEntityLight(int entityId) {
        return lightOwnerEntityIds.contains(entityId);
    }

    java.util.List<FirstPersonShadowModelPlacement.LightConstraint> firstPersonLightConstraints() {
        return firstPersonLights;
    }

    int activeCount() { return active == null ? selected.size() : active.size(); }

    Map<Object, Placement> selectedSnapshot() { return Map.copyOf(selected); }

    private static Placement place(Point point, Spectrum spectrum, SceneCamera camera, float volume) {
        return new Placement((float) (point.x() - camera.originX()), (float) point.y(),
                (float) (point.z() - camera.originZ()), spectrum, volume);
    }

    private static double interpolate(double previous, double current, float fraction) {
        return previous + (current - previous) * fraction;
    }

    enum Slot { HELD, OFFHAND, ENTITY, LIGHTNING, LIGHTNING_MID, LIGHTNING_HIGH, LIGHTNING_CLOUD }
    record Key(int entityId, Slot slot) {}
    private record Candidate(Key key, Placement placement, double distanceSquared) {}
    private record Flash(World world, long tick, Point position, float strength) {}
    record Spectrum(BlockLightColor color, float radius, float radiance) {}
    record Point(double x, double y, double z) {
        double distanceSquared(SceneCamera camera) {
            double dx = x - camera.eyeX(), dy = y - camera.eyeY(), dz = z - camera.eyeZ();
            return dx * dx + dy * dy + dz * dz;
        }
    }

    record Placement(float x, float y, float z, Spectrum spectrum, float volume) {
        LightInfo describe() {
            var color = spectrum.color();
            float radiance = spectrum.radiance();
            return LightInfo.builder().radiance(radiance * color.red(), radiance * color.green(), radiance * color.blue())
                    .sphereExt(LightInfoSphereEXT.builder().position(x, y, z).radius(spectrum.radius())
                            .volumetricRadianceScale(volume).build())
                    .build();
        }
    }

    /** Optional GTNH Backhand (and legacy Battlegear2) offhand reader without compile-time coupling. */
    private static final class OffhandAccess {
        private static final MethodHandle BACKHAND_GET_OFFHAND = findBackhandOffhand();
        private static final Class<?> BATTLEGEAR_INV_CLASS = findClass("mods.battlegear2.api.core.InventoryPlayerBattle");
        private static final MethodHandle BATTLEGEAR_IS_BATTLEMODE = findBattlegearMethod("battlegear2$isBattlemode", boolean.class);
        private static final MethodHandle BATTLEGEAR_GET_OFFHAND = findBattlegearOffhand();
        private static volatile boolean backhandFailed;
        private static volatile boolean battlegearFailed;

        private static Class<?> findClass(String name) {
            try {
                return Class.forName(name, false, EntityLights.class.getClassLoader());
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        private static MethodHandle findBackhandOffhand() {
            Class<?> utils = findClass("xonin.backhand.api.core.BackhandUtils");
            if (utils == null) return null;
            try {
                return MethodHandles.publicLookup().findStatic(utils, "getOffhandItem",
                        MethodType.methodType(ItemStack.class, EntityPlayer.class));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        private static MethodHandle findBattlegearMethod(String name, Class<?> returnType) {
            Class<?> battlePlayer = findClass("mods.battlegear2.api.core.IBattlePlayer");
            if (battlePlayer == null) return null;
            try {
                return MethodHandles.publicLookup()
                        .findVirtual(battlePlayer, name, MethodType.methodType(returnType))
                        .asType(MethodType.methodType(returnType, EntityPlayer.class));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        private static MethodHandle findBattlegearOffhand() {
            if (BATTLEGEAR_INV_CLASS == null) return null;
            try {
                return MethodHandles.publicLookup()
                        .findVirtual(BATTLEGEAR_INV_CLASS, "getCurrentOffhandWeapon", MethodType.methodType(ItemStack.class))
                        .asType(MethodType.methodType(ItemStack.class, Object.class));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        static ItemStack getOffhandItem(EntityPlayer player) {
            if (player == null || player.inventory == null) return null;
            if (BACKHAND_GET_OFFHAND != null && !backhandFailed) {
                try {
                    return (ItemStack) BACKHAND_GET_OFFHAND.invokeExact(player);
                } catch (Error error) {
                    throw error;
                } catch (Throwable failure) {
                    backhandFailed = true;
                }
            }
            if (BATTLEGEAR_INV_CLASS != null && BATTLEGEAR_IS_BATTLEMODE != null && BATTLEGEAR_GET_OFFHAND != null
                    && !battlegearFailed && BATTLEGEAR_INV_CLASS.isInstance(player.inventory)) {
                try {
                    if ((boolean) BATTLEGEAR_IS_BATTLEMODE.invokeExact(player)) {
                        return (ItemStack) BATTLEGEAR_GET_OFFHAND.invokeExact((Object) player.inventory);
                    }
                } catch (Error error) {
                    throw error;
                } catch (Throwable failure) {
                    battlegearFailed = true;
                }
            }
            return null;
        }
    }
}
