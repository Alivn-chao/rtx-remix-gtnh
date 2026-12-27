package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.ForgeTerrainBuild;
import com.nvidia.rtxremix.gtnh.terrain.ForgeTerrainDraw;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MovingObjectPosition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.ArrayList;
import java.util.List;

@Mixin(RenderGlobal.class)
public abstract class RenderGlobalMixin implements ForgeTerrainDraw {
    @Shadow private WorldClient theWorld;
    @Shadow private List<WorldRenderer> glRenderLists;

    @WrapOperation(method = "renderSortedRenderers", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderGlobal;renderAllRenderLists(ID)V"), require = 0)
    private void remixGtnh$submitOpaqueLayer(RenderGlobal renderer, int pass, double partialTicks,
            Operation<Void> original) {
        if (pass == 0 && !RemixClient.angelicaLoaded() && !Minecraft.getMinecraft().gameSettings.advancedOpengl
                && !glRenderLists.isEmpty()) {
            RemixClient.assessPrimaryTerrain(covered -> {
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
            });
        }
        original.call(renderer, pass, partialTicks);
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
        TerrainScene.syncModdedLeafGraphics(Minecraft.getMinecraft());
        long atlasGeneration = RemixClient.beginTerrainRendererReload((RenderGlobal) (Object) this, theWorld);
        original.call();
        RemixClient.endTerrainRendererReload(atlasGeneration);
    }

    @WrapMethod(method = "drawSelectionBox")
    private void remixGtnh$captureBlockOutline(EntityPlayer player, MovingObjectPosition hit, int subID,
            float partialTicks, Operation<Void> original) {
        if (RemixClient.captureBlockOutline(player, hit, subID)) return;
        original.call(player, hit, subID, partialTicks);
    }

    @WrapMethod(method = "drawBlockDamageTexture(Lnet/minecraft/client/renderer/Tessellator;Lnet/minecraft/entity/EntityLivingBase;F)V",
            remap = false)
    private void remixGtnh$captureBlockDamage(Tessellator tessellator, EntityLivingBase viewer, float partialTicks,
            Operation<Void> original) {
        if (RemixClient.captureBlockDamage((RenderGlobal) (Object) this, tessellator, viewer, partialTicks)) return;
        original.call(tessellator, viewer, partialTicks);
    }
}
