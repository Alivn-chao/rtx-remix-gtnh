package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.ForgeTerrainBuild;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.ArrayList;
import java.util.List;

@Mixin(RenderGlobal.class)
public abstract class RenderGlobalMixin {
    @Shadow private WorldClient theWorld;
    @Shadow private List<WorldRenderer> glRenderLists;

    @WrapOperation(method = "renderSortedRenderers", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderGlobal;renderAllRenderLists(ID)V"), require = 0)
    private void remixGtnh$submitOpaqueLayer(RenderGlobal renderer, int pass, double partialTicks,
            Operation<Void> original) {
        if (pass == 0 && !RemixClient.angelicaLoaded() && !Minecraft.getMinecraft().gameSettings.advancedOpengl
                && !glRenderLists.isEmpty()) {
            RemixClient.assessPrimaryTerrain(covered -> {
                    for (WorldRenderer section : glRenderLists) {
                        if (section.needsUpdate || !(section instanceof ForgeTerrainBuild version)
                                || !covered.covers(section.posX, section.posY, section.posZ, section,
                                        version.remixGtnh$terrainBuildVersion())) return false;
                    }
                    return true;
            });
        }
        if (pass != 1) {
            original.call(renderer, pass, partialTicks);
            return;
        }
        RemixClient.renderCapturedTranslucent(() -> {
            var builds = new ArrayList<TerrainSection.Build>(glRenderLists.size());
            for (var section : glRenderLists) {
                // The display list can still use the last completed build while a replacement is queued.
                if (!(section instanceof ForgeTerrainBuild version)) return null;
                builds.add(new TerrainSection.Build(section.posX, section.posY, section.posZ, section,
                        version.remixGtnh$terrainBuildVersion()));
            }
            return builds;
        }, () -> original.call(renderer, pass, partialTicks));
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
