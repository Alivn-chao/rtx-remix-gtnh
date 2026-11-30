package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.ForgeTerrainBuild;
import com.nvidia.rtxremix.gtnh.terrain.ForgeTerrainDraw;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.util.Vec3;
import net.minecraftforge.client.MinecraftForgeClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

@Mixin(RenderGlobal.class)
public abstract class RenderGlobalMixin implements ForgeTerrainDraw {
    @Shadow private WorldClient theWorld;
    @Shadow private List<WorldRenderer> glRenderLists;
    @Shadow private int renderEntitiesStartupCounter;

    @WrapOperation(method = "renderSortedRenderers", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderGlobal;renderAllRenderLists(ID)V"), require = 0)
    private void remixGtnh$submitOpaqueLayer(RenderGlobal renderer, int pass, double partialTicks,
            Operation<Void> original) {
        if (pass == 0 && !RemixClient.angelicaLoaded() && !Minecraft.getMinecraft().gameSettings.advancedOpengl
                && !glRenderLists.isEmpty() && RemixClient.replaceForgeOpaqueLayer(this::remixGtnh$coversOpaqueLayer,
                        renderEntitiesStartupCounter <= 0, () -> original.call(renderer, pass, partialTicks))) {
            return;
        }
        original.call(renderer, pass, partialTicks);
    }

    @Inject(method = "renderEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/EntityRenderer;disableLightmap(D)V"), require = 0)
    private void remixGtnh$captureOffFrustumEntities(EntityLivingBase viewer, ICamera camera, float partialTicks,
            CallbackInfo ci) {
        if (MinecraftForgeClient.getRenderPass() == 0 && !RemixClient.angelicaLoaded()) {
            RemixClient.captureOffFrustumEntities(theWorld, viewer, partialTicks);
        }
    }

    @Unique
    private boolean remixGtnh$coversOpaqueLayer(TerrainSection.OpaqueCoverage covered) {
        boolean hasCompiledSection = false;
        for (WorldRenderer section : glRenderLists) {
            if (!(section instanceof ForgeTerrainBuild build)) return false;
            int version = build.remixGtnh$opaqueDisplayListVersion();
            if (version == ForgeTerrainBuild.EMPTY_DISPLAY_LIST) continue;
            hasCompiledSection = true;
            if (section.needsUpdate || version < 0
                    || !covered.covers(section.posX, section.posY, section.posZ, section, version)) return false;
        }
        return hasCompiledSection;
    }

    @Override
    public List<TerrainSection.Build> remixGtnh$translucentBuilds(int rendered) {
        if (rendered == 0) return List.of();
        if (rendered != glRenderLists.size()) return null;
        var builds = new ArrayList<TerrainSection.Build>();
        for (var section : glRenderLists) {
            // The display list can still use the last completed build while a replacement is queued.
            if (!(section instanceof ForgeTerrainBuild build)) return null;
            int version = build.remixGtnh$translucentDisplayListVersion();
            if (version == ForgeTerrainBuild.EMPTY_DISPLAY_LIST) continue;
            builds.add(new TerrainSection.Build(section.posX, section.posY, section.posZ, section, version));
        }
        return builds;
    }

    @WrapMethod(method = "loadRenderers")
    private void remixGtnh$acknowledgeTerrainReload(Operation<Void> original) {
        long atlasGeneration = RemixClient.beginTerrainRendererReload((RenderGlobal) (Object) this, theWorld);
        original.call();
        RemixClient.endTerrainRendererReload(atlasGeneration);
    }

    @ModifyExpressionValue(method = {"renderClouds", "renderCloudsFancy"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/WorldClient;getCloudColour(F)Lnet/minecraft/util/Vec3;"), require = 0)
    private Vec3 remixGtnh$tintClouds(Vec3 original, float partialTicks) {
        return RemixClient.cloudColor(original, partialTicks);
    }
}
