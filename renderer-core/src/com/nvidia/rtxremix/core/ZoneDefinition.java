/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Locale;
import java.util.Objects;

/**
 * Spatial atmosphere zone definition supporting sphere and axis-aligned box shapes
 * with smoothstep fade bands and optional dimension filtering, ported from NVIDIA
 * RTX Remix Community Edition {@code ZoneDefinition}.
 *
 * <p>Grammar:
 * <pre>
 * &lt;name&gt; ([--inner r] [--outer r] [--center x y z] | --box x1 y1 z1 x2 y2 z2 [--fade d])
 *        [--dim &lt;id|any&gt;] [--channel mc.zone.&lt;stem&gt;]
 * </pre>
 */
public final class ZoneDefinition {
    public enum Shape { SPHERE, BOX }

    public static final double DEFAULT_INNER_RADIUS = 10.0;
    public static final double DEFAULT_FADE_BAND = 20.0;
    public static final String ZONE_CHANNEL_PREFIX = "mc.zone.";

    private final String name;
    private final String channel;
    private final Shape shape;
    private final Integer dimensionId; // null = any dimension

    // Sphere parameters
    private final double cx, cy, cz;
    private final double innerRadius, outerRadius;

    // Box parameters (normalized min <= max)
    private final double minX, minY, minZ;
    private final double maxX, maxY, maxZ;
    private final double fadeDistance;

    private ZoneDefinition(String name, String channel, Shape shape, Integer dimensionId,
            double cx, double cy, double cz, double innerRadius, double outerRadius,
            double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
            double fadeDistance) {
        this.name = Objects.requireNonNull(name, "name");
        this.channel = Objects.requireNonNull(channel, "channel");
        this.shape = Objects.requireNonNull(shape, "shape");
        this.dimensionId = dimensionId;
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
        this.innerRadius = innerRadius;
        this.outerRadius = outerRadius;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        this.fadeDistance = fadeDistance;
    }

    public static ZoneDefinition sphere(String name, String channel, Integer dimensionId,
            double cx, double cy, double cz, double innerRadius, double outerRadius) {
        validateNameAndChannel(name, channel);
        if (!Double.isFinite(cx) || !Double.isFinite(cy) || !Double.isFinite(cz)
                || !Double.isFinite(innerRadius) || !Double.isFinite(outerRadius)) {
            throw new IllegalArgumentException("Sphere zone coordinates and radii must be finite");
        }
        if (innerRadius < 0.0 || innerRadius >= outerRadius) {
            throw new IllegalArgumentException("Sphere zone requires 0 <= inner < outer");
        }
        return new ZoneDefinition(name, channel, Shape.SPHERE, dimensionId,
                cx, cy, cz, innerRadius, outerRadius, 0, 0, 0, 0, 0, 0, 0);
    }

    public static ZoneDefinition box(String name, String channel, Integer dimensionId,
            double x1, double y1, double z1, double x2, double y2, double z2, double fadeDistance) {
        validateNameAndChannel(name, channel);
        if (!Double.isFinite(x1) || !Double.isFinite(y1) || !Double.isFinite(z1)
                || !Double.isFinite(x2) || !Double.isFinite(y2) || !Double.isFinite(z2)
                || !Double.isFinite(fadeDistance)) {
            throw new IllegalArgumentException("Box zone coordinates and fade must be finite");
        }
        if (fadeDistance <= 0.0) {
            throw new IllegalArgumentException("Box zone requires fade > 0");
        }
        return new ZoneDefinition(name, channel, Shape.BOX, dimensionId,
                0, 0, 0, 0, 0,
                Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2),
                fadeDistance);
    }

    public static boolean isValidStem(String stem) {
        if (stem == null || stem.isEmpty() || stem.startsWith("--")) return false;
        for (int i = 0; i < stem.length(); i++) {
            char c = stem.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!ok) return false;
        }
        return true;
    }

    /**
     * Parses zone arguments starting with {@code <name>} (immediately after {@code define}).
     */
    public static ZoneDefinition parseArgs(String[] args, int offset,
            double defaultX, double defaultY, double defaultZ, Integer defaultDim) {
        if (args == null || offset >= args.length) {
            throw new IllegalArgumentException("Missing zone name");
        }
        String name = args[offset].trim();
        if (!isValidStem(name)) {
            throw new IllegalArgumentException("Invalid zone name '" + name + "'");
        }
        String channel = ZONE_CHANNEL_PREFIX + name.toLowerCase(Locale.ROOT);
        Integer dim = defaultDim;
        boolean hasBox = false;
        boolean hasCenter = false;
        boolean hasInner = false;
        boolean hasOuter = false;
        boolean hasFade = false;

        double cx = defaultX, cy = defaultY, cz = defaultZ;
        double inner = DEFAULT_INNER_RADIUS, outer = DEFAULT_INNER_RADIUS + DEFAULT_FADE_BAND;
        double x1 = 0, y1 = 0, z1 = 0, x2 = 0, y2 = 0, z2 = 0;
        double fade = DEFAULT_FADE_BAND;

        int i = offset + 1;
        while (i < args.length) {
            String flag = args[i];
            switch (flag) {
                case "--inner" -> {
                    requireArgs(args, i, 1, flag);
                    inner = parseDouble(args[++i], flag);
                    hasInner = true;
                }
                case "--outer" -> {
                    requireArgs(args, i, 1, flag);
                    outer = parseDouble(args[++i], flag);
                    hasOuter = true;
                }
                case "--center" -> {
                    requireArgs(args, i, 3, flag);
                    cx = parseDouble(args[++i], flag);
                    cy = parseDouble(args[++i], flag);
                    cz = parseDouble(args[++i], flag);
                    hasCenter = true;
                }
                case "--box" -> {
                    requireArgs(args, i, 6, flag);
                    x1 = parseDouble(args[++i], flag);
                    y1 = parseDouble(args[++i], flag);
                    z1 = parseDouble(args[++i], flag);
                    x2 = parseDouble(args[++i], flag);
                    y2 = parseDouble(args[++i], flag);
                    z2 = parseDouble(args[++i], flag);
                    hasBox = true;
                }
                case "--fade" -> {
                    requireArgs(args, i, 1, flag);
                    fade = parseDouble(args[++i], flag);
                    hasFade = true;
                }
                case "--channel" -> {
                    requireArgs(args, i, 1, flag);
                    String raw = args[++i].trim().toLowerCase(Locale.ROOT);
                    channel = raw.startsWith(ZONE_CHANNEL_PREFIX) ? raw : ZONE_CHANNEL_PREFIX + raw;
                }
                case "--dim" -> {
                    requireArgs(args, i, 1, flag);
                    String raw = args[++i].trim();
                    if ("any".equalsIgnoreCase(raw) || "*".equals(raw)) {
                        dim = null;
                    } else {
                        try {
                            dim = Integer.parseInt(raw);
                        } catch (NumberFormatException error) {
                            throw new IllegalArgumentException("Invalid dimension '" + raw + "'");
                        }
                    }
                }
                default -> throw new IllegalArgumentException("Unknown zone option '" + flag + "'");
            }
            i++;
        }

        if (hasBox) {
            if (hasCenter || hasInner || hasOuter) {
                throw new IllegalArgumentException("--box cannot be combined with --center, --inner, or --outer");
            }
            return box(name, channel, dim, x1, y1, z1, x2, y2, z2, fade);
        }
        if (hasFade) {
            throw new IllegalArgumentException("--fade is only valid with --box");
        }
        if (hasInner && !hasOuter) {
            outer = inner + DEFAULT_FADE_BAND;
        } else if (!hasInner && hasOuter) {
            inner = Math.max(0.0, outer - DEFAULT_FADE_BAND);
        }
        return sphere(name, channel, dim, cx, cy, cz, inner, outer);
    }

    /** Evaluates smoothstep spatial blend weight in [0, 1] for a camera at (x, y, z) in dimensionId. */
    public float weight(int currentDimension, double x, double y, double z) {
        if (dimensionId != null && dimensionId != currentDimension) return 0.0f;
        double t;
        if (shape == Shape.SPHERE) {
            double dx = x - cx;
            double dy = y - cy;
            double dz = z - cz;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist <= innerRadius) return 1.0f;
            if (dist >= outerRadius) return 0.0f;
            t = (outerRadius - dist) / (outerRadius - innerRadius);
        } else {
            double ox = Math.max(minX - x, Math.max(0.0, x - maxX));
            double oy = Math.max(minY - y, Math.max(0.0, y - maxY));
            double oz = Math.max(minZ - z, Math.max(0.0, z - maxZ));
            double outside = Math.sqrt(ox * ox + oy * oy + oz * oz);
            if (outside <= 0.0) return 1.0f;
            if (outside >= fadeDistance) return 0.0f;
            t = 1.0 - (outside / fadeDistance);
        }
        double smooth = t * t * (3.0 - 2.0 * t);
        return (float) smooth;
    }

    /** Serializes to lossless canonical CLI syntax for persistence and display. */
    public String toCanonicalLine() {
        var sb = new StringBuilder();
        sb.append(name);
        if (shape == Shape.SPHERE) {
            sb.append(String.format(Locale.ROOT, " --center %.2f %.2f %.2f --inner %.2f --outer %.2f",
                    cx, cy, cz, innerRadius, outerRadius));
        } else {
            sb.append(String.format(Locale.ROOT, " --box %.2f %.2f %.2f %.2f %.2f %.2f --fade %.2f",
                    minX, minY, minZ, maxX, maxY, maxZ, fadeDistance));
        }
        sb.append(" --dim ").append(dimensionId == null ? "any" : dimensionId);
        sb.append(" --channel ").append(channel);
        return sb.toString();
    }

    public String name() { return name; }
    public String channel() { return channel; }
    public String channelStem() {
        return channel.startsWith(ZONE_CHANNEL_PREFIX)
                ? channel.substring(ZONE_CHANNEL_PREFIX.length()) : channel;
    }
    public Shape shape() { return shape; }
    public Integer dimensionId() { return dimensionId; }

    private static void validateNameAndChannel(String name, String channel) {
        if (!isValidStem(name)) {
            throw new IllegalArgumentException("Invalid zone name '" + name + "'");
        }
        String stem = channel != null && channel.startsWith(ZONE_CHANNEL_PREFIX)
                ? channel.substring(ZONE_CHANNEL_PREFIX.length()) : channel;
        if (!isValidStem(stem)) {
            throw new IllegalArgumentException("Invalid zone channel '" + channel + "'");
        }
    }

    private static void requireArgs(String[] args, int index, int count, String flag) {
        if (index + count >= args.length) {
            throw new IllegalArgumentException("Missing value(s) for " + flag);
        }
    }

    private static double parseDouble(String raw, String flag) {
        try {
            double v = Double.parseDouble(raw);
            if (!Double.isFinite(v)) throw new IllegalArgumentException("Non-finite value for " + flag);
            return v;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Invalid number '" + raw + "' for " + flag);
        }
    }
}
