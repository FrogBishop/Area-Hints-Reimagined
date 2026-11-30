package io.github.imsng1019.ahr.maps;

import static org.junit.Assert.*;

import com.google.gson.*;

import io.github.imsng1019.ahr.data.*;

import org.junit.Test;

import java.util.*;

public class MapShapeTest {
    private static List<MapShape> from(String... primitives) {
        var fields =
                Json.parse(
                                "{\"name\":{\"fallback\":\"area\"},\"predicate\":{\"expression\":\"0\",\"primitives\":["
                                        + String.join(",", primitives)
                                        + "]}}")
                        .getAsJsonObject();
        var root = new JsonObject();
        WorldFiles.put(root, null, List.of("A"), fields);
        return MapShape.collect(new RegionTree(root));
    }

    private static Set<List<Integer>> fill(MapShape part, MapViewport view) {
        var pixels = new HashSet<List<Integer>>();
        part.fill(
                view,
                (x, y, r, b) -> {
                    for (int row = y; row < b; row++)
                        for (int col = x; col < r; col++)
                            assertTrue(
                                    "A primitive must blend each map pixel once",
                                    pixels.add(List.of(col, row)));
                });
        return pixels;
    }

    @Test
    public void holesAndInvertedPrismsUseParityOnBothMaps() {
        String p =
                """
                {"prism":{"insideAtInfinity":false,"y":[3,8],"vertices":[[-8,-8],[8,-8],[8,8],[-8,8],[-8,-8],[-2,-2],[2,-2],[2,2],[-2,2],[-2,-2],[-8,-8]]}}
                """;
        var normal = from(p).getFirst();
        var inverted = from(p.replace("false", "true")).getFirst();
        var view = new MapViewport(0, 0, 1, 1, 0, 10, 10, false);
        var a = fill(normal, view);
        var b = fill(inverted, view);
        assertEquals(240, a.size());
        assertEquals(160, b.size());
        assertTrue(Collections.disjoint(a, b));
        assertFalse(normal.covers(0, 0));
        assertTrue(inverted.covers(0, 0));
        assertTrue(normal.covers(2, 0));
        assertTrue(inverted.covers(2, 0));
        assertEquals(3, normal.height.low());
        assertEquals(8, normal.height.high());
        var surface = normal.surface(-64, 319);
        assertTrue(surface.getAsJsonArray("positions").size() > 0);
    }

    @Test
    public void roundMinimapClipsFillsAndRotatedLines() {
        var huge =
                from("{\"cylinder\":{\"center\":[0,0],\"radiusSquared\":18446744073709551615,\"y\":\"unbounded\"}}")
                        .getFirst();
        var view = new MapViewport(100, -200, 2, 0, 1, 8, 8, true);
        var pixels = fill(huge, view);
        assertFalse(pixels.isEmpty());
        for (var pt : pixels) assertTrue(Math.hypot(pt.get(0) + .5, pt.get(1) + .5) <= 8);
        var ends = new ArrayList<Double>();
        view.line(95, -200, 105, -200, (x, y, xx, yy) -> Collections.addAll(ends, x, y, xx, yy));
        assertEquals(List.of(0d, -8d, 0d, 8d), ends);
        var cylinder = huge.surface(-64, 319);
        assertTrue(cylinder.get("open").getAsBoolean());
        assertEquals(383, cylinder.get("height").getAsDouble(), 0);
    }

    @Test
    public void projectedTrianglesUseReferencedVerticesAndPreserveArrayOrder() {
        var parts =
                from(
                        "{\"sphere\":{\"center\":[1,20,1],\"radiusSquared\":3}}",
                        """
                        {"polyhedron":{"vertices":[[0,0,0],[8,0,0],[0,0,8],[0,8,0],[99,99,99]],"faces":[[0,1,2],[0,3,1],[0,2,3],[1,3,2]],"insideAtInfinity":false}}
                        """);
        assertEquals(0, parts.getFirst().index);
        assertEquals(1, parts.getLast().index);
        assertEquals(19, parts.getFirst().height.low());
        assertEquals(21, parts.getFirst().height.high());
        var solid = parts.getLast();
        assertTrue(solid.covers(3, 3));
        assertTrue(solid.covers(4, 4));
        assertFalse(solid.covers(6, 6));
        assertFalse(solid.covers(99, 99));
        assertEquals(36, solid.surface(-64, 319).getAsJsonArray("positions").size());
        var version = fill(solid, new MapViewport(0, 0, 1, 1, 0, 10, 10, false));
        assertTrue(version.contains(List.of(2, 2)));
        assertFalse(version.contains(List.of(6, 6)));
    }

    @Test
    public void mapFlagsAreIndependentAndDefaultOn() {
        var settings = new JsonObject();
        for (var integration : MapIntegration.values()) assertTrue(integration.enabled(settings));
        settings.add(
                MapIntegration.FIELD, Json.parse("{\"xaeroWorldMap\":false,\"blueMap\":true}"));
        assertFalse(MapIntegration.WORLD_MAP.enabled(settings));
        assertTrue(MapIntegration.MINIMAP.enabled(settings));
        assertTrue(MapIntegration.BLUE_MAP.enabled(settings));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MapIntegration.validate(
                                Json.parse("{\"xaeroMinimap\":\"false\"}").getAsJsonObject()));
    }
}
