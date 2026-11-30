package io.github.imsng1019.ahr.client;

import io.github.imsng1019.ahr.data.*;
import io.github.imsng1019.ahr.maps.*;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.*;

public final class ClientMaps {
    private static AreaHintsClient client;
    private static final Map<WorldFiles.Dimension, List<MapShape>> shapes = new IdentityHashMap<>();
    private static Map<String, WorldFiles.Dimension> snapshot;

    private ClientMaps() {}

    static void init(AreaHintsClient mod) {
        client = mod;
    }

    static void clear() {
        shapes.clear();
        snapshot = null;
    }

    public static List<MapShape> shapes(MapIntegration map, String dimension) {
        if (client == null || !client.regions.ready || !map.enabled(client.regions.settings))
            return List.of();
        if (snapshot != client.regions.active) {
            shapes.keySet().removeIf(d -> !client.regions.active.containsValue(d));
            snapshot = client.regions.active;
        }
        var data = snapshot.get(dimension);
        return data == null
                ? List.of()
                : shapes.computeIfAbsent(data, d -> MapShape.collect(d.tree()));
    }

    public static int color(MapShape shape) {
        return OutlineColor.resolve(shape.region.outlineColor, client.settings.outlineColor());
    }

    public interface Line {
        void draw(double x, double y, double xx, double yy, int color);
    }

    public interface Fill {
        void rect(int x, int y, int right, int bottom, int color);
    }

    public static void draw(List<MapShape> parts, MapViewport view, Fill fill, Line sink) {
        if (!(view.scale() > 0 && view.halfWidth() > 0 && view.halfHeight() > 0)) return;
        for (var part : parts) {
            int tint = 0x38000000 | (color(part) & 0xffffff);
            part.fill(view, (x, y, r, b) -> fill.rect(x, y, r, b, tint));
        }
        for (var part : parts) {
            int color = color(part);
            MapShape.Stroke clipped = (x, y, xx, yy) -> sink.draw(x, y, xx, yy, color);
            part.project(
                    view.x(),
                    view.z(),
                    view.range(),
                    view.scale(),
                    (x, z, xx, zz) -> view.line(x, z, xx, zz, clipped));
        }
    }

    public static Component name(MapShape part) {
        var name = part.region.name(Minecraft.getInstance().getLanguageManager().getSelected(), "");
        String path = Json.path(part.region.path).toString();
        return Component.literal(name.isEmpty() ? path : name + "  " + path);
    }

    public static Component detail(MapShape part) {
        var line = MenuPage.tr("map.part", part.index, MenuPage.tr(part.type));
        if (part.type.equals("polyhedron")) return line;
        return line.copy()
                .append("  ")
                .append(
                        part.height.unbounded()
                                ? MenuPage.tr("map.unbounded")
                                : MenuPage.tr("map.height", part.height.low(), part.height.high()));
    }
}
