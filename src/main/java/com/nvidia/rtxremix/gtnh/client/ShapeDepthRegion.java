package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

/** Conservative, half-open pixel bounds in the depth mask's lower-left viewport. */
final class ShapeDepthRegion {
    int left, bottom, right, top;

    void reset(int width, int height) {
        left = width;
        bottom = height;
        right = top = 0;
    }

    int width() { return right - left; }
    int height() { return top - bottom; }

    long area() {
        long w = (long) right - left;
        long h = (long) top - bottom;
        return w > 0 && h > 0 ? w * h : 0L;
    }

    boolean isEmpty() {
        return left >= right || bottom >= top;
    }

    boolean small(int width, int height) {
        return width > 0 && height > 0 && !isEmpty() && area() <= (long) width * height / 4;
    }

    void set(ShapeDepthRegion other) {
        left = other.left;
        bottom = other.bottom;
        right = other.right;
        top = other.top;
    }

    boolean overlaps(ShapeDepthRegion other) {
        return left < other.right && other.left < right && bottom < other.top && other.bottom < top;
    }

    boolean touchesExact(ShapeDepthRegion other) {
        if (isEmpty() || other.isEmpty()) return false;
        return (bottom == other.bottom && top == other.top && (right == other.left || other.right == left))
                || (left == other.left && right == other.right && (top == other.bottom || other.top == bottom));
    }

    boolean canCoalesceZeroWaste(ShapeDepthRegion other) {
        return overlaps(other) || touchesExact(other);
    }

    void include(ShapeDepthRegion other) {
        left = Math.min(left, other.left);
        right = Math.max(right, other.right);
        bottom = Math.min(bottom, other.bottom);
        top = Math.max(top, other.top);
    }

    // Bound the homogeneous coordinates independently. This also covers intersections produced
    // by clipping triangles. A box crossing the eye plane cannot safely narrow the replay.
    boolean project(int width, int height, Matrix4fc m, DepthBounds b) {
        return project(width, height, m, b, null);
    }

    boolean project(int width, int height, Matrix4fc m, DepthBounds b, Vector3fc sectionOffset) {
        if (b == null || !b.valid() || !m.isFinite()) return false;
        double x = ((double) b.minX() + b.maxX()) * 0.5;
        double y = ((double) b.minY() + b.maxY()) * 0.5;
        double z = ((double) b.minZ() + b.maxZ()) * 0.5;
        double dx = b.maxX() - x, dy = b.maxY() - y, dz = b.maxZ() - z;
        if (sectionOffset != null) {
            if (!sectionOffset.isFinite()) return false;
            // Include Forge's (position + 8) * 1.000001 - 8 before the camera offset.
            // Account for cancellation in local coordinates before adding that offset.
            dx += (Math.abs(x) + dx + 16) * 4e-6;
            dy += (Math.abs(y) + dy + 16) * 4e-6;
            dz += (Math.abs(z) + dz + 16) * 4e-6;
            x += sectionOffset.x();
            y += sectionOffset.y();
            z += sectionOffset.z();
        }
        double w = m.m03() * x + m.m13() * y + m.m23() * z + m.m33();
        double rx = m.m00() * x + m.m10() * y + m.m20() * z + m.m30();
        double ry = m.m01() * x + m.m11() * y + m.m21() * z + m.m31();
        // Allow for single precision dot products on the GPU, including cancellation.
        double ax = dx + (Math.abs(x) + dx) * 2e-6;
        double ay = dy + (Math.abs(y) + dy) * 2e-6;
        double az = dz + (Math.abs(z) + dz) * 2e-6;
        double dw = radius(m.m03(), m.m13(), m.m23(), m.m33(), ax, ay, az);
        double sx = radius(m.m00(), m.m10(), m.m20(), m.m30(), ax, ay, az);
        double sy = radius(m.m01(), m.m11(), m.m21(), m.m31(), ax, ay, az);
        double lo = w - dw, hi = w + dw;
        if (lo <= 0 || hi > 1e30 || Math.abs(rx) + sx > 1e30 || Math.abs(ry) + sy > 1e30) return false;
        left = lower(rx - sx, lo, hi, width);
        right = width - lower(-rx - sx, lo, hi, width);
        bottom = lower(ry - sy, lo, hi, height);
        top = height - lower(-ry - sy, lo, hi, height);
        return true;
    }

    private static double radius(float a, float b, float c, float d, double x, double y, double z) {
        return Math.abs(a) * x + Math.abs(b) * y + Math.abs(c) * z + (Math.abs(d) + 1.0) * 2e-6;
    }

    private static int lower(double value, double lo, double hi, int size) {
        double ndc = value / (value < 0 ? lo : hi);
        // Expand by a further pixel for viewport subpixel rounding.
        return Math.max(0, (int) ((Math.max(-1.0, Math.min(ndc, 1.0)) + 1) * 0.5 * size) - 1);
    }
}
