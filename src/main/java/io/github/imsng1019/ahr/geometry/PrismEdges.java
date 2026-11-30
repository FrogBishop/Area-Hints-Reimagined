package io.github.imsng1019.ahr.geometry;

import java.math.BigInteger;
import java.util.*;
import java.util.function.BiConsumer;

public final class PrismEdges {
    private PrismEdges() {}

    private record Support(long dx, long dz, BigInteger offset) {}

    public static void forEach(List<Point> points, BiConsumer<Point, Point> edge) {
        var flat = points.stream().map(p -> new Point(p.x(), 0, p.z())).toList();
        // XOR intervals on each supporting line. A bridge cancels even
        // when its outward and return trips use different subdivisions.
        var events = new HashMap<Support, TreeSet<Point>>();
        for (int i = 0; i < flat.size(); i++) {
            Point a = flat.get(i), b = flat.get((i + 1) % flat.size());
            long dx = (long) b.x() - a.x(), dz = (long) b.z() - a.z();
            if (dx == 0 && dz == 0) continue;
            long g = BigInteger.valueOf(dx).gcd(BigInteger.valueOf(dz)).longValueExact();
            if (dx < 0 || (dx == 0 && dz < 0)) g = -g;
            dx /= g;
            dz /= g;
            var offset =
                    BigInteger.valueOf(dx)
                            .multiply(BigInteger.valueOf(a.z()))
                            .subtract(BigInteger.valueOf(dz).multiply(BigInteger.valueOf(a.x())));
            var ends =
                    events.computeIfAbsent(
                            new Support(dx, dz, offset),
                            k ->
                                    new TreeSet<>(
                                            Comparator.comparingInt(Point::x)
                                                    .thenComparingInt(Point::z)));
            if (!ends.add(a)) ends.remove(a);
            if (!ends.add(b)) ends.remove(b);
        }
        for (var ends : events.values()) {
            var it = ends.iterator();
            while (it.hasNext()) {
                Point a = it.next(), b = it.next();
                edge.accept(a, b);
            }
        }
    }
}
