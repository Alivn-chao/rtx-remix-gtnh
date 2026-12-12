package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.lang.reflect.Method;

/** Optional GT 5.09.54.265 adapter. The generic dispatcher emits nothing for a basic non-IMTERenderer. */
final class BasicMachinePass {
    private static final String BASE = "gregtech.api.metatileentity.BaseMetaTileEntity";
    private static final String BASIC = "gregtech.api.metatileentity.implementations.MTEBasicMachineWithRecipe";
    private static final String DISPATCHER = "gregtech.common.render.BaseMetaTileEntityRenderer";
    private Method metaTile, active;
    private Class<?> customRenderer;

    boolean terrainOnly(World world, Object tile) {
        if (!(tile instanceof TileEntity te) || !BASE.equals(te.getClass().getName()) || te.isInvalid()
                || te.getWorldObj() != world || world.getTileEntity(te.xCoord, te.yCoord, te.zCoord) != te) return false;
        var renderer = TileEntityRendererDispatcher.instance.getSpecialRenderer(te);
        if (renderer != null && !DISPATCHER.equals(renderer.getClass().getName())) return false;
        try {
            if (metaTile == null) {
                customRenderer = Class.forName("gregtech.common.render.IMTERenderer", false, te.getClass().getClassLoader());
                active = te.getClass().getMethod("isActive");
                metaTile = te.getClass().getMethod("getMetaTileEntity");
            }
            Object machine = metaTile.invoke(te);
            return machine != null && BASIC.equals(machine.getClass().getName()) && !customRenderer.isInstance(machine)
                    && Boolean.FALSE.equals(active.invoke(te));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return false;
        }
    }
}
