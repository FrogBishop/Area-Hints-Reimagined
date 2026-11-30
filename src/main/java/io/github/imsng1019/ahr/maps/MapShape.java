package io.github.imsng1019.ahr.maps;

import com.google.gson.*;

import io.github.imsng1019.ahr.data.*;
import io.github.imsng1019.ahr.geometry.*;

import net.minecraft.world.phys.Vec3;

import java.awt.geom.*;
import java.math.BigInteger;
import java.util.*;

/** One saved primitive, retaining the region path and its original array index. */
public final class MapShape {
    public record Segment(Point a, Point b) {}

    public interface Stroke {
        void line(double x1, double z1, double x2, double z2);
    }

    public final RegionTree.Node region;
    public final int index;
    public final String type;
    public final Bounds.Axis height;
    private final Primitive membership;
    private final Bounds box;
    private final Point center;
    private final double radius;
    private final List<Segment> edges = new ArrayList<>();
    private final List<List<Point>> triangles = new ArrayList<>();
    private final boolean infinity;
    private double[] silhouette;
    private List<Point> prismWalk = List.of();

    public interface Span {
        void fill(int x, int y, int right, int bottom);
    }

    /** Fill each projected pixel once per primitive, including concave and inverted footprints. */
    public void fill(MapViewport view, Span sink) {
        if (center != null) {
            double cx = view.pixelX(center.x(), center.z()),
                    cy = view.pixelY(center.x(), center.z()),
                    r = radius * view.scale();
            int first = (int) Math.max(Math.ceil(-view.halfHeight() - .5), Math.ceil(cy - r - .5));
            int last = (int) Math.min(Math.floor(view.halfHeight() - .5), Math.floor(cy + r - .5));
            for (int y = first; y <= last; y++) {
                double dy = Math.abs(y + .5 - cy),
                        half = Math.sqrt(Math.max(0, (r - dy) * (r + dy)));
                span(view, sink, y, cx - half, cx + half);
            }
            return;
        }
        int first = (int) Math.ceil(-view.halfHeight() - .5),
                end = (int) Math.ceil(view.halfHeight() - .5);
        if (end <= first) return;
        if (!infinity
                && (box.empty()
                        || box.x().low() > view.x() + view.range()
                        || box.x().high() < view.x() - view.range()
                        || box.z().low() > view.z() + view.range()
                        || box.z().high() < view.z() - view.range())) return;
        var crossings = new ArrayList<ArrayList<Double>>(Collections.nCopies(end - first, null));
        if (!(type.equals("polyhedron") && infinity)) {
            planarEdges(
                    (x, z, xx, zz) -> {
                        double a = view.pixelX(x, z),
                                b = view.pixelY(x, z),
                                c = view.pixelX(xx, zz),
                                d = view.pixelY(xx, zz);
                        if (b == d) return;
                        int from = (int) Math.max(first, Math.ceil(Math.min(b, d) - .5));
                        int until = (int) Math.min(end, Math.ceil(Math.max(b, d) - .5));
                        for (int y = from; y < until; y++) {
                            var row = crossings.get(y - first);
                            if (row == null) {
                                row = new ArrayList<>();
                                crossings.set(y - first, row);
                            }
                            row.add(Math.fma((y + .5 - b) / (d - b), c - a, a));
                        }
                    });
        }
        for (int y = first; y < end; y++) {
            var row = crossings.get(y - first);
            boolean in = infinity;
            double left = -view.halfWidth();
            if (row != null) {
                row.sort(Double::compare);
                for (double edge : row) {
                    if (in) span(view, sink, y, left, edge);
                    in = !in;
                    left = edge;
                }
            }
            if (in) span(view, sink, y, left, view.halfWidth());
        }
    }

    private static void span(MapViewport v, Span sink, int y, double left, double right) {
        double limit = v.halfWidth();
        if (v.round()) {
            double r = Math.min(limit, v.halfHeight()), dy = Math.abs(y + .5);
            if (dy >= r) return;
            limit = Math.sqrt((r - dy) * (r + dy));
        }
        int x = (int) Math.ceil(Math.max(-limit, left) - .5),
                end = (int) Math.ceil(Math.min(limit, right) - .5);
        if (x < end) sink.fill(x, y, end, y + 1);
    }

    public static List<MapShape> collect(RegionTree tree) {
        var result = new ArrayList<MapShape>();
        collect(tree.root, result);
        return List.copyOf(result);
    }

    private static void collect(RegionTree.Node parent, List<MapShape> result) {
        for (var node : parent.children.values()) {
            var parts = node.json.getAsJsonObject("predicate").getAsJsonArray("primitives");
            for (int i = 0; i < parts.size(); i++)
                result.add(new MapShape(node, i, parts.get(i).getAsJsonObject()));
            collect(node, result);
        }
    }

    private MapShape(RegionTree.Node region, int index, JsonObject tagged) {
        this.region = region;
        this.index = index;
        type = tagged.keySet().iterator().next();
        var data = tagged.getAsJsonObject(type);
        membership = region.predicate.primitive(index);
        box = membership.bounds();
        if (membership instanceof Primitive.Radial r) {
            center = r.center();
            radius = Math.sqrt(r.radiusSquared().doubleValue());
            height = r.cylinder() ? r.height() : r.bounds().y();
            infinity = false;
        } else {
            center = null;
            radius = 0;
            infinity = Json.bool(data.get("insideAtInfinity"));
            var raw = data.getAsJsonArray("vertices").asList();
            if (type.equals("prism")) {
                height = Bounds.Axis.read(data.get("y"));
                prismWalk = raw.stream().map(v -> Point.readXZ(v, 0)).toList();
                PrismEdges.forEach(prismWalk, (a, b) -> edges.add(new Segment(a, b)));
            } else {
                height = Bounds.ANY;
                var vertices = raw.stream().map(Point::read).toList();
                var seen = new HashSet<Long>();
                for (var face : data.getAsJsonArray("faces")) {
                    Point f = Point.read(face);
                    triangles.add(
                            List.of(vertices.get(f.x()), vertices.get(f.y()), vertices.get(f.z())));
                    int[] ids = {f.x(), f.y(), f.z()};
                    for (int j = 0; j < 3; j++) {
                        int a = ids[j], b = ids[(j + 1) % 3];
                        if (seen.add(
                                ((long) Math.min(a, b) << 32)
                                        | Integer.toUnsignedLong(Math.max(a, b))))
                            edges.add(new Segment(vertices.get(a), vertices.get(b)));
                    }
                }
            }
        }
    }

    public boolean covers(int x, int z) {
        if (!type.equals("polyhedron")) {
            int y = type.equals("sphere") ? center.y() : height.low();
            var p = new Point(x, y, z);
            return box.contains(p) && membership.contains(p);
        }
        if (infinity) return true;
        if (box.empty() || !box.x().contains(x) || !box.z().contains(z)) return false;
        for (var tri : triangles) {
            Point a = tri.get(0), b = tri.get(1), c = tri.get(2);
            if (x < Math.min(a.x(), Math.min(b.x(), c.x()))
                    || x > Math.max(a.x(), Math.max(b.x(), c.x()))
                    || z < Math.min(a.z(), Math.min(b.z(), c.z()))
                    || z > Math.max(a.z(), Math.max(b.z(), c.z()))) continue;
            int u = side(a, b, x, z), v = side(b, c, x, z), w = side(c, a, x, z);
            if ((u >= 0 && v >= 0 && w >= 0) || (u <= 0 && v <= 0 && w <= 0)) return true;
        }
        return false;
    }

    private static int side(Point a, Point b, int x, int z) {
        return BigInteger.valueOf((long) b.x() - a.x())
                .multiply(BigInteger.valueOf((long) z - a.z()))
                .compareTo(
                        BigInteger.valueOf((long) b.z() - a.z())
                                .multiply(BigInteger.valueOf((long) x - a.x())));
    }

    /** The range encloses the viewport, in blocks. Only the visible arc needs tessellation. */
    public void project(double viewX, double viewZ, double range, double scale, Stroke draw) {
        if (center != null) {
            if (radius == 0) {
                double tick = Math.max(0.5, 2 / scale);
                draw.line(center.x() - tick, center.z(), center.x() + tick, center.z());
                draw.line(center.x(), center.z() - tick, center.x(), center.z() + tick);
                return;
            }
            double dx = viewX - center.x(), dz = viewZ - center.z(), d = Math.hypot(dx, dz);
            if (Math.abs(d - radius) > range) return;
            double mid = 0, span = Math.PI;
            if (d > 0 && range < d + radius) {
                mid = Math.atan2(dz, dx);
                double delta = d - radius;
                span =
                        2
                                * Math.asin(
                                        Math.sqrt(
                                                Math.clamp(
                                                        (range - delta)
                                                                * (range + delta)
                                                                / (4 * d * radius),
                                                        0,
                                                        1)));
            }
            double step =
                    Math.min(
                            Math.PI / 12,
                            4 * Math.asin(Math.sqrt(Math.min(1, 0.25 / (2 * scale * radius)))));
            int n = Math.max(1, (int) Math.ceil(2 * span / step));
            double x = center.x() + radius * Math.cos(mid - span),
                    z = center.z() + radius * Math.sin(mid - span);
            for (int i = 1; i <= n; i++) {
                double t = mid - span + 2 * span * i / n;
                double xx = center.x() + radius * Math.cos(t),
                        zz = center.z() + radius * Math.sin(t);
                draw.line(x, z, xx, zz);
                x = xx;
                z = zz;
            }
        } else planarEdges(draw);
    }

    private void planarEdges(Stroke draw) {
        if (type.equals("polyhedron")) {
            if (silhouette == null) silhouette = makeSilhouette();
            for (int i = 0; i < silhouette.length; i += 4)
                draw.line(silhouette[i], silhouette[i + 1], silhouette[i + 2], silhouette[i + 3]);
        } else {
            for (var edge : edges) draw.line(edge.a.x(), edge.a.z(), edge.b.x(), edge.b.z());
        }
    }

    private double[] makeSilhouette() {
        var area = new Area();
        for (var t : triangles) {
            Path2D.Double path = new Path2D.Double();
            path.moveTo(t.getFirst().x(), t.getFirst().z());
            path.lineTo(t.get(1).x(), t.get(1).z());
            path.lineTo(t.get(2).x(), t.get(2).z());
            path.closePath();
            area.add(new Area(path));
        }
        var result = new ArrayList<Double>();
        if (area.isEmpty()) {
            for (var e : edges)
                Collections.addAll(
                        result,
                        (double) e.a.x(),
                        (double) e.a.z(),
                        (double) e.b.x(),
                        (double) e.b.z());
        } else {
            var xy = new double[6];
            double x = 0, z = 0, startX = 0, startZ = 0;
            for (var it = area.getPathIterator(null); !it.isDone(); it.next()) {
                int op = it.currentSegment(xy);
                if (op == PathIterator.SEG_MOVETO) {
                    startX = x = xy[0];
                    startZ = z = xy[1];
                    continue;
                }
                double xx = op == PathIterator.SEG_CLOSE ? startX : xy[0],
                        zz = op == PathIterator.SEG_CLOSE ? startZ : xy[1];
                Collections.addAll(result, x, z, xx, zz);
                x = xx;
                z = zz;
            }
        }
        return result.stream().mapToDouble(Double::doubleValue).toArray();
    }

    public List<List<Vec3>> wire(int dimensionMinY, int dimensionMaxY) {
        var lines = new ArrayList<List<Vec3>>();
        double low = height.unbounded() ? dimensionMinY : height.low(),
                high = height.unbounded() ? dimensionMaxY : height.high();
        if (center != null) {
            if (radius == 0) {
                double y = type.equals("sphere") ? center.y() : low;
                lines.add(
                        List.of(
                                new Vec3(center.x() - .5, y, center.z()),
                                new Vec3(center.x() + .5, y, center.z())));
                lines.add(
                        List.of(
                                new Vec3(center.x(), y, center.z() - .5),
                                new Vec3(center.x(), y, center.z() + .5)));
                if (type.equals("cylinder") && low < high)
                    post(lines, center.x(), center.z(), low, high);
            } else if (type.equals("sphere")) {
                for (int plane = 0; plane < 3; plane++) lines.add(ring(plane, center.y()));
            } else {
                lines.add(ring(0, low));
                if (high != low) {
                    lines.add(ring(0, high));
                    for (int i = 0; i < 8; i++) {
                        double angle = i * Math.PI / 4;
                        post(
                                lines,
                                center.x() + radius * Math.cos(angle),
                                center.z() + radius * Math.sin(angle),
                                low,
                                high);
                    }
                }
            }
        } else if (type.equals("prism")) {
            var corners = new LinkedHashSet<Point>();
            for (var e : edges) {
                lines.add(
                        List.of(new Vec3(e.a.x(), low, e.a.z()), new Vec3(e.b.x(), low, e.b.z())));
                if (high != low)
                    lines.add(
                            List.of(
                                    new Vec3(e.a.x(), high, e.a.z()),
                                    new Vec3(e.b.x(), high, e.b.z())));
                corners.add(e.a);
                corners.add(e.b);
            }
            if (high != low) for (var p : corners) post(lines, p.x(), p.z(), low, high);
        } else {
            for (var e : edges)
                lines.add(
                        List.of(
                                new Vec3(e.a.x(), e.a.y(), e.a.z()),
                                new Vec3(e.b.x(), e.b.y(), e.b.z())));
        }
        return lines;
    }

    /**
     * Web meshes use local vertices so that large absolute world coordinates keep their precision.
     */
    public JsonObject surface(int minY, int maxY) {
        double low = height.unbounded() ? minY : height.low(),
                high = height.unbounded() ? maxY : height.high();
        var description = new JsonObject();
        Vec3 origin;
        if (center != null) {
            if (radius == 0) return null;
            origin =
                    new Vec3(
                            center.x(),
                            type.equals("sphere") ? center.y() : (low + high) / 2,
                            center.z());
            description.addProperty("kind", type);
            description.addProperty("radius", radius);
            if (type.equals("cylinder")) {
                description.addProperty("height", high - low);
                description.addProperty("open", height.unbounded());
            }
        } else {
            var anchor = edges.isEmpty() ? new Point(0, 0, 0) : edges.getFirst().a;
            origin = new Vec3(anchor.x(), type.equals("prism") ? low : anchor.y(), anchor.z());
            var positions = new JsonArray();
            if (type.equals("prism")) {
                if (high > low)
                    for (var e : edges) {
                        quad(
                                positions,
                                origin,
                                new Vec3(e.a.x(), low, e.a.z()),
                                new Vec3(e.b.x(), low, e.b.z()),
                                new Vec3(e.b.x(), high, e.b.z()),
                                new Vec3(e.a.x(), high, e.a.z()));
                    }
                if (!height.unbounded()) {
                    var caps = new PrismCaps(prismWalk, infinity);
                    caps.forEach(
                            Integer.MIN_VALUE,
                            Integer.MAX_VALUE,
                            Integer.MIN_VALUE,
                            Integer.MAX_VALUE,
                            (a, b, c, d, z0, z1) -> {
                                quad(
                                        positions,
                                        origin,
                                        new Vec3(a, low, z0),
                                        new Vec3(b, low, z0),
                                        new Vec3(c, low, z1),
                                        new Vec3(d, low, z1));
                                if (high > low)
                                    quad(
                                            positions,
                                            origin,
                                            new Vec3(a, high, z0),
                                            new Vec3(b, high, z0),
                                            new Vec3(c, high, z1),
                                            new Vec3(d, high, z1));
                            });
                }
            } else
                for (var tri : triangles)
                    for (var p : tri)
                        append(positions, p.x() - origin.x, p.y() - origin.y, p.z() - origin.z);
            if (positions.isEmpty()) return null;
            description.addProperty("kind", "triangles");
            description.add("positions", positions);
        }
        var at = new JsonArray();
        append(at, origin.x, origin.y, origin.z);
        description.add("origin", at);
        description.addProperty("revision", Json.digest(description.toString()));
        return description;
    }

    private static void quad(JsonArray out, Vec3 origin, Vec3 a, Vec3 b, Vec3 c, Vec3 d) {
        for (var p : List.of(a, b, c, a, c, d))
            append(out, p.x - origin.x, p.y - origin.y, p.z - origin.z);
    }

    private static void append(JsonArray out, double x, double y, double z) {
        out.add(x);
        out.add(y);
        out.add(z);
    }

    private List<Vec3> ring(int plane, double y) {
        var line = new ArrayList<Vec3>();
        for (int i = 0; i < 128; i++) {
            double u = radius * Math.cos(i * Math.PI / 64), v = radius * Math.sin(i * Math.PI / 64);
            line.add(
                    switch (plane) {
                        case 0 -> new Vec3(center.x() + u, y, center.z() + v);
                        case 1 -> new Vec3(center.x() + u, y + v, center.z());
                        default -> new Vec3(center.x(), y + u, center.z() + v);
                    });
        }
        line.add(line.getFirst());
        return line;
    }

    private static void post(List<List<Vec3>> lines, double x, double z, double low, double high) {
        lines.add(List.of(new Vec3(x, low, z), new Vec3(x, high, z)));
    }
}
