package io.github.imsng1019.ahr.maps;

/** Coordinates are relative to the map center. Clip before submitting float vertices. */
public record MapViewport(
        double x,
        double z,
        double scale,
        double cos,
        double sin,
        double halfWidth,
        double halfHeight,
        boolean round) {
    public double pixelX(double wx, double wz) {
        return ((wx - x) * cos - (wz - z) * sin) * scale;
    }

    public double pixelY(double wx, double wz) {
        return ((wx - x) * sin + (wz - z) * cos) * scale;
    }

    public double range() {
        return Math.hypot(halfWidth, halfHeight) / scale;
    }

    public void line(double ax, double az, double bx, double bz, MapShape.Stroke sink) {
        double x1 = pixelX(ax, az), y1 = pixelY(ax, az), x2 = pixelX(bx, bz), y2 = pixelY(bx, bz);
        double dx = x2 - x1, dy = y2 - y1, first = 0, last = 1;
        for (int axis = 0; axis < 2; axis++) {
            double a = axis == 0 ? x1 : y1,
                    b = axis == 0 ? x2 : y2,
                    limit = axis == 0 ? halfWidth : halfHeight;
            if (Math.min(a, b) > limit || Math.max(a, b) < -limit) return;
            if (a == b) continue;
            double t0 = (-limit - a) / (b - a), t1 = (limit - a) / (b - a);
            first = Math.max(first, Math.min(t0, t1));
            last = Math.min(last, Math.max(t0, t1));
        }
        if (first >= last) return;
        double a = Math.fma(first, dx, x1), b = Math.fma(first, dy, y1);
        double c = Math.fma(last, dx, x1), d = Math.fma(last, dy, y1);
        if (round) {
            // The rectangular clip above also bounds the quadratic's intermediate values.
            double u = c - a, v = d - b, length = Math.hypot(u, v);
            if (length == 0) return;
            u /= length;
            v /= length;
            double cross = a * v - b * u, radius = Math.min(halfWidth, halfHeight);
            if (Math.abs(cross) >= radius) return;
            double along = -(a * u + b * v), reach = Math.sqrt((radius - cross) * (radius + cross));
            double start = Math.max(0, along - reach), end = Math.min(length, along + reach);
            if (start >= end) return;
            sink.line(a + u * start, b + v * start, a + u * end, b + v * end);
        } else if (a != c || b != d) sink.line(a, b, c, d);
    }
}
