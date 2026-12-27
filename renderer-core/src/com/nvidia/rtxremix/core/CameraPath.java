/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.List;

/**
 * Shape-preserving PCHIP (Fritsch-Carlson monotone piecewise cubic Hermite) camera spline,
 * matching upstream CE {@code CameraPath} with unwrapped yaw, shortest-arc 24k time-of-day,
 * per-segment overshoot clamping, and optional FOV interpolation.
 */
public final class CameraPath {
    public static final double TICKS_PER_DAY = 24000.0;

    public record Waypoint(
            double timeSeconds,
            double x,
            double y,
            double z,
            double yaw,
            double pitch,
            double timeOfDay,
            Double fov) {
        public Waypoint(double timeSeconds, double x, double y, double z,
                double yaw, double pitch, double timeOfDay) {
            this(timeSeconds, x, y, z, yaw, pitch, timeOfDay, null);
        }

        public Waypoint {
            if (!Double.isFinite(timeSeconds) || timeSeconds < 0.0) {
                throw new IllegalArgumentException("Waypoint timeSeconds must be finite and >= 0");
            }
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Double.isFinite(yaw) || !Double.isFinite(pitch) || !Double.isFinite(timeOfDay)) {
                throw new IllegalArgumentException("Waypoint coordinates and angles must be finite");
            }
            if (fov != null && (!Double.isFinite(fov) || fov < 10.0 || fov > 150.0)) {
                throw new IllegalArgumentException("Waypoint FOV must be in [10, 150]");
            }
        }
    }

    public record Sample(
            double x,
            double y,
            double z,
            double yaw,
            double pitch,
            double timeOfDay,
            Double fov) {}

    private final List<Waypoint> waypoints;
    private final double[] times;
    private final double[] xs, ys, zs, yaws, pitches, tods, fovs;
    private final double[] dx, dy, dz, dyaw, dpitch, dtod, dfov;
    private final boolean hasFov;

    public CameraPath(List<Waypoint> waypoints) {
        if (waypoints == null || waypoints.size() < 2) {
            throw new IllegalArgumentException("CameraPath requires at least 2 waypoints");
        }
        int n = waypoints.size();
        this.waypoints = List.copyOf(waypoints);
        this.times = new double[n];
        this.xs = new double[n];
        this.ys = new double[n];
        this.zs = new double[n];
        this.yaws = new double[n];
        this.pitches = new double[n];
        this.tods = new double[n];

        boolean allHaveFov = true;
        for (int i = 0; i < n; i++) {
            Waypoint w = this.waypoints.get(i);
            if (i > 0 && w.timeSeconds() <= times[i - 1]) {
                throw new IllegalArgumentException("Waypoint timestamps must strictly increase");
            }
            times[i] = w.timeSeconds();
            xs[i] = w.x();
            ys[i] = w.y();
            zs[i] = w.z();
            yaws[i] = i == 0 ? w.yaw() : unwrapAngle(yaws[i - 1], w.yaw());
            pitches[i] = Math.max(-90.0, Math.min(90.0, w.pitch()));
            double wrappedTod = wrapPositive(w.timeOfDay(), TICKS_PER_DAY);
            tods[i] = i == 0 ? wrappedTod : unwrapModular(tods[i - 1], wrappedTod, TICKS_PER_DAY);
            if (w.fov() == null) allHaveFov = false;
        }
        this.hasFov = allHaveFov;
        if (allHaveFov) {
            this.fovs = new double[n];
            for (int i = 0; i < n; i++) this.fovs[i] = this.waypoints.get(i).fov();
            this.dfov = pchipSlopes(times, fovs);
        } else {
            this.fovs = null;
            this.dfov = null;
        }
        this.dx = pchipSlopes(times, xs);
        this.dy = pchipSlopes(times, ys);
        this.dz = pchipSlopes(times, zs);
        this.dyaw = pchipSlopes(times, yaws);
        this.dpitch = pchipSlopes(times, pitches);
        this.dtod = pchipSlopes(times, tods);
    }

    public List<Waypoint> waypoints() { return waypoints; }
    public double startSeconds() { return times[0]; }
    public double durationSeconds() { return times[times.length - 1] - times[0]; }
    public double endSeconds() { return times[times.length - 1]; }

    /** Evaluates the path at relative elapsed seconds {@code elapsed} in {@code [0, durationSeconds()]}. */
    public Sample sample(double elapsed) {
        double t = times[0] + Math.max(0.0, Math.min(durationSeconds(), elapsed));
        int last = times.length - 1;
        if (t <= times[0]) {
            return new Sample(xs[0], ys[0], zs[0], yaws[0], pitches[0],
                    wrapPositive(tods[0], TICKS_PER_DAY), hasFov ? fovs[0] : null);
        }
        if (t >= times[last]) {
            return new Sample(xs[last], ys[last], zs[last], yaws[last], pitches[last],
                    wrapPositive(tods[last], TICKS_PER_DAY), hasFov ? fovs[last] : null);
        }
        int seg = findSegment(t);
        double h = times[seg + 1] - times[seg];
        double u = (t - times[seg]) / h;
        double x = evalHermiteClamped(xs[seg], xs[seg + 1], dx[seg], dx[seg + 1], h, u);
        double y = evalHermiteClamped(ys[seg], ys[seg + 1], dy[seg], dy[seg + 1], h, u);
        double z = evalHermiteClamped(zs[seg], zs[seg + 1], dz[seg], dz[seg + 1], h, u);
        double yaw = evalHermiteClamped(yaws[seg], yaws[seg + 1], dyaw[seg], dyaw[seg + 1], h, u);
        double pitch = Math.max(-90.0, Math.min(90.0,
                evalHermiteClamped(pitches[seg], pitches[seg + 1], dpitch[seg], dpitch[seg + 1], h, u)));
        double tod = wrapPositive(evalHermiteClamped(tods[seg], tods[seg + 1], dtod[seg], dtod[seg + 1], h, u),
                TICKS_PER_DAY);
        Double fov = hasFov ? evalHermiteClamped(fovs[seg], fovs[seg + 1], dfov[seg], dfov[seg + 1], h, u) : null;
        return new Sample(x, y, z, yaw, pitch, tod, fov);
    }

    private int findSegment(double t) {
        int lo = 0;
        int hi = times.length - 2;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (t < times[mid]) hi = mid - 1;
            else if (t >= times[mid + 1]) lo = mid + 1;
            else return mid;
        }
        return Math.max(0, Math.min(times.length - 2, lo));
    }

    private static double evalHermiteClamped(double y0, double y1, double m0, double m1, double h, double u) {
        double u2 = u * u;
        double u3 = u2 * u;
        double h00 = 2.0 * u3 - 3.0 * u2 + 1.0;
        double h10 = u3 - 2.0 * u2 + u;
        double h01 = -2.0 * u3 + 3.0 * u2;
        double h11 = u3 - u2;
        double val = h00 * y0 + h10 * h * m0 + h01 * y1 + h11 * h * m1;
        double lo = Math.min(y0, y1);
        double hi = Math.max(y0, y1);
        return Math.max(lo, Math.min(hi, val));
    }

    /** Fritsch-Carlson shape-preserving PCHIP derivatives (zero overshoot on monotone data). */
    private static double[] pchipSlopes(double[] t, double[] y) {
        int n = t.length;
        double[] slopes = new double[n];
        if (n == 2) {
            double secant = (y[1] - y[0]) / (t[1] - t[0]);
            slopes[0] = secant;
            slopes[1] = secant;
            return slopes;
        }
        double[] h = new double[n - 1];
        double[] d = new double[n - 1];
        for (int i = 0; i < n - 1; i++) {
            h[i] = t[i + 1] - t[i];
            d[i] = (y[i + 1] - y[i]) / h[i];
        }
        for (int i = 1; i < n - 1; i++) {
            if (d[i - 1] * d[i] > 0.0) {
                double w1 = 2.0 * h[i] + h[i - 1];
                double w2 = h[i] + 2.0 * h[i - 1];
                slopes[i] = (w1 + w2) / (w1 / d[i - 1] + w2 / d[i]);
            } else {
                slopes[i] = 0.0;
            }
        }
        slopes[0] = endpointSlope(h[0], h[1], d[0], d[1]);
        slopes[n - 1] = endpointSlope(h[n - 2], h[n - 3], d[n - 2], d[n - 3]);
        return slopes;
    }

    private static double endpointSlope(double h0, double h1, double d0, double d1) {
        double m = ((2.0 * h0 + h1) * d0 - h0 * d1) / (h0 + h1);
        if (Math.signum(m) != Math.signum(d0)) return 0.0;
        if (Math.signum(d0) != Math.signum(d1) && Math.abs(m) > 3.0 * Math.abs(d0)) {
            return 3.0 * d0;
        }
        return m;
    }

    static double unwrapAngle(double reference, double next) {
        double delta = ((next - reference + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        if (delta <= -180.0) delta += 360.0;
        return reference + delta;
    }

    static double unwrapModular(double reference, double next, double period) {
        double half = period * 0.5;
        double delta = ((next - reference + half) % period + period) % period - half;
        if (delta <= -half) delta += period;
        return reference + delta;
    }

    static double wrapPositive(double value, double period) {
        double wrapped = value % period;
        return wrapped < 0.0 ? wrapped + period : wrapped;
    }
}
