/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.DimensionSkyProfile;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Reflection-backed dimension inspector for GTNH 2.9.3 worlds (Galacticraft, GalaxySpace,
 * Twilight Forest, Personal Space, Overworld) with zero compile-time mod dependencies.
 */
final class DimensionSkyAdapter {
    private static final String GC_PROVIDER_INTERFACE =
            "micdoodle8.mods.galacticraft.api.world.IGalacticraftWorldProvider";

    private static final ClassValue<ProviderAccess> ACCESS = new ClassValue<>() {
        @Override
        protected ProviderAccess computeValue(Class<?> type) {
            return ProviderAccess.inspect(type);
        }
    };

    private DimensionSkyAdapter() {}

    static DimensionSkyProfile.Profile inspect(World world) {
        if (world == null || world.provider == null) return DimensionSkyProfile.GENERIC;
        WorldProvider provider = world.provider;
        ProviderAccess access = ACCESS.get(provider.getClass());
        boolean hasSpaceAtmo = access.readHasAtmosphere(provider);
        float solarSize = access.readSolarSize(provider);
        double meteorFreq = access.readMeteorFrequency(provider);
        float[] skyRgb = access.readSpaceSkyColor(provider);
        return DimensionSkyProfile.classify(
                provider.dimensionId,
                provider.getClass().getName(),
                provider.hasNoSky,
                access.isGalacticraft,
                hasSpaceAtmo,
                solarSize,
                meteorFreq,
                skyRgb[0], skyRgb[1], skyRgb[2]);
    }

    private static final class ProviderAccess {
        final boolean isGalacticraft;
        final Method hasAtmosphere;
        final Method getSolarSize;
        final Method getMeteorFrequency;
        final Method getSkyColorNoArg;

        private ProviderAccess(boolean isGalacticraft, Method hasAtmosphere, Method getSolarSize,
                Method getMeteorFrequency, Method getSkyColorNoArg) {
            this.isGalacticraft = isGalacticraft;
            this.hasAtmosphere = hasAtmosphere;
            this.getSolarSize = getSolarSize;
            this.getMeteorFrequency = getMeteorFrequency;
            this.getSkyColorNoArg = getSkyColorNoArg;
        }

        static ProviderAccess inspect(Class<?> type) {
            boolean gc = implementsInterface(type, GC_PROVIDER_INTERFACE);
            if (!gc) {
                String name = type.getName();
                gc = name.startsWith("micdoodle8.mods.galacticraft.") || name.startsWith("galaxyspace.");
            }
            if (!gc) return new ProviderAccess(false, null, null, null, null);
            return new ProviderAccess(
                    true,
                    findMethod(type, "hasAtmosphere"),
                    findMethod(type, "getSolarSize"),
                    findMethod(type, "getMeteorFrequency"),
                    findMethod(type, "getSkyColor"));
        }

        boolean readHasAtmosphere(WorldProvider provider) {
            if (hasAtmosphere == null) return false;
            try {
                return Boolean.TRUE.equals(hasAtmosphere.invoke(provider));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return false;
            }
        }

        float readSolarSize(WorldProvider provider) {
            if (getSolarSize == null) return 1.0f;
            try {
                Object val = getSolarSize.invoke(provider);
                return val instanceof Number n ? n.floatValue() : 1.0f;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return 1.0f;
            }
        }

        double readMeteorFrequency(WorldProvider provider) {
            if (getMeteorFrequency == null) return 0.0;
            try {
                Object val = getMeteorFrequency.invoke(provider);
                return val instanceof Number n ? n.doubleValue() : 0.0;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return 0.0;
            }
        }

        float[] readSpaceSkyColor(WorldProvider provider) {
            float[] rgb = {0.0f, 0.0f, 0.0f};
            if (getSkyColorNoArg == null) return rgb;
            try {
                Object vec = getSkyColorNoArg.invoke(provider);
                if (vec != null) {
                    Field fx = vec.getClass().getField("x");
                    Field fy = vec.getClass().getField("y");
                    Field fz = vec.getClass().getField("z");
                    rgb[0] = ((Number) fx.get(vec)).floatValue();
                    rgb[1] = ((Number) fy.get(vec)).floatValue();
                    rgb[2] = ((Number) fz.get(vec)).floatValue();
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            }
            return rgb;
        }

        private static boolean implementsInterface(Class<?> type, String interfaceName) {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Class<?> iface : c.getInterfaces()) {
                    if (interfaceName.equals(iface.getName()) || implementsInterface(iface, interfaceName)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private static Method findMethod(Class<?> type, String name) {
            try {
                Method m = type.getMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                return null;
            }
        }
    }
}
