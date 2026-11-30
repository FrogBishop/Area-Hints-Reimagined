package io.github.imsng1019.ahr.maps;

import com.flowpowered.math.vector.Vector3d;
import com.google.gson.JsonObject;

import de.bluecolored.bluemap.api.*;
import de.bluecolored.bluemap.api.markers.*;
import de.bluecolored.bluemap.api.math.Color;
import de.bluecolored.bluemap.api.math.Line;

import io.github.imsng1019.ahr.data.*;
import io.github.imsng1019.ahr.fabric.AreaHints;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

public final class BlueMapOutlines {
    public static final String SET = "area-hints-reimagined";
    private static final Map<MinecraftServer, BlueMapOutlines> sessions = new IdentityHashMap<>();
    private final MinecraftServer server;
    private BlueMapAPI api;

    private record Installed(BlueMapMap map, WorldFiles.Dimension data, MarkerSet markers) {}

    private final Map<String, Installed> installed = new HashMap<>();
    private final Consumer<BlueMapAPI> enable, disable;
    private static final String SCRIPT = "area-hints-reimagined/primitive-surfaces.js";

    // BlueMap's marker serializer includes subclass fields in the live marker feed.
    private static final class SurfaceLine extends LineMarker {
        private final JsonObject ahrSurface;

        SurfaceLine(String label, Line line, JsonObject surface) {
            super(label, line);
            ahrSurface = surface;
        }
    }

    private static void installScript(BlueMapAPI api) {
        try (var resource =
                Objects.requireNonNull(BlueMapOutlines.class.getResourceAsStream("/" + SCRIPT))) {
            Json.write(
                    api.getWebApp().getWebRoot().resolve(SCRIPT),
                    new String(resource.readAllBytes(), StandardCharsets.UTF_8));
            api.getWebApp().registerScript(SCRIPT);
        } catch (IOException e) {
            AreaHints.LOG.error("Could not install BlueMap surface renderer", e);
        }
    }

    private BlueMapOutlines(MinecraftServer server) {
        this.server = server;
        enable =
                instance -> {
                    installScript(
                            instance); // WebApp requires registration during its enable callback.
                    server.execute(
                            () -> {
                                if (sessions.get(server) != this) return;
                                clear();
                                api = instance;
                                refresh();
                            });
                };
        disable =
                instance ->
                        server.execute(
                                () -> {
                                    if (api == instance) {
                                        clear();
                                        api = null;
                                    }
                                });
    }

    public static void register() {
        ServerLifecycleEvents.SERVER_STARTED.register(
                server -> {
                    var bridge = new BlueMapOutlines(server);
                    sessions.put(server, bridge);
                    BlueMapAPI.onDisable(bridge.disable);
                    BlueMapAPI.onEnable(bridge.enable);
                });
        ServerLifecycleEvents.SERVER_STOPPING.register(
                server -> {
                    var bridge = sessions.remove(server);
                    if (bridge == null) return;
                    BlueMapAPI.unregisterListener(bridge.enable);
                    BlueMapAPI.unregisterListener(bridge.disable);
                    bridge.clear();
                    bridge.api = null;
                });
    }

    public static void changed(MinecraftServer server) {
        var bridge = sessions.get(server);
        if (bridge != null) bridge.refresh();
    }

    private void clear() {
        for (var entry : installed.values()) entry.map.getMarkerSets().remove(SET, entry.markers);
        installed.clear();
    }

    private void refresh() {
        if (api == null) return;
        try {
            var files = AreaHints.world(server);
            var seen = new HashSet<String>();
            if (MapIntegration.BLUE_MAP.enabled(files.settings())) {
                for (var level : server.getAllLevels()) {
                    var data = files.dimensions().get(level.dimension().identifier().toString());
                    if (data == null || data.tree().root.children.isEmpty()) continue;
                    var world = api.getWorld(level);
                    if (world.isEmpty()) continue;
                    for (var map : world.get().getMaps()) {
                        seen.add(map.getId());
                        var old = installed.get(map.getId());
                        if (old != null
                                && old.data == data
                                && map.getMarkerSets().get(SET) == old.markers) continue;
                        var markers = markers(data, level.getMinY(), level.getMaxY());
                        map.getMarkerSets().put(SET, markers);
                        installed.put(map.getId(), new Installed(map, data, markers));
                    }
                }
            }
            for (var map : api.getMaps())
                if (!seen.contains(map.getId())) map.getMarkerSets().remove(SET);
            installed.keySet().retainAll(seen);
        } catch (RuntimeException e) {
            AreaHints.LOG.error("Could not update BlueMap region outlines", e);
        }
    }

    public static MarkerSet markers(WorldFiles.Dimension data, int minY, int maxY) {
        var set = new MarkerSet("Area Hints Reimagined");
        for (var part : MapShape.collect(data.tree())) {
            String path = Json.path(part.region.path).toString();
            String name = part.region.name("", part.region.path.getLast());
            String label =
                    (name + " " + path + " #" + part.index)
                            .replace("&", "&amp;")
                            .replace("<", "&lt;")
                            .replace(">", "&gt;")
                            .replace("\"", "&quot;")
                            .replace("'", "&#39;");
            String key = Json.digest(path) + "-" + part.index + "-";
            var color =
                    new Color(
                            OutlineColor.resolve(part.region.outlineColor, OutlineColor.DEFAULT)
                                    & 0xffffff,
                            1f);
            var surface = part.surface(minY, maxY);
            int i = 0;
            for (var wire : part.wire(minY, maxY)) {
                var line = new Line(wire.stream().map(p -> new Vector3d(p.x, p.y, p.z)).toList());
                var marker =
                        i == 0 && surface != null
                                ? new SurfaceLine(label, line, surface)
                                : new LineMarker(label, line);
                marker.setDepthTestEnabled(false);
                marker.setLineWidth(2);
                marker.setLineColor(color);
                marker.setListed(i == 0);
                set.put(key + i++, marker);
            }
            if (i == 0 && surface != null) {
                var marker =
                        new SurfaceLine(label, new Line(Vector3d.ZERO, Vector3d.ZERO), surface);
                marker.setLineWidth(0);
                marker.setLineColor(new Color(0, 0f));
                // Keep the surface color available even for a region without a rim.
                surface.addProperty(
                        "color",
                        OutlineColor.resolve(part.region.outlineColor, OutlineColor.DEFAULT)
                                & 0xffffff);
                set.put(key + "surface", marker);
            }
        }
        return set;
    }
}
