package io.github.imsng1019.ahr.client;

import de.bluecolored.bluemap.api.*;
import de.bluecolored.bluemap.api.gson.MarkerGson;

import io.github.imsng1019.ahr.data.*;
import io.github.imsng1019.ahr.fabric.AreaHints;
import io.github.imsng1019.ahr.maps.BlueMapOutlines;

import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.fabricmc.loader.api.FabricLoader;

import java.io.*;
import java.nio.file.*;
import java.util.Map;

final class BlueMapGameCheck {
    private BlueMapGameCheck() {}

    static void prepare() {
        // The isolated test uses the client already installed by Loom. BlueMap's
        // external download permission stays off, as does its public HTTP listener.
        try {
            Path dir = FabricLoader.getInstance().getGameDir();
            Path config = FabricLoader.getInstance().getConfigDir().resolve("bluemap");
            Files.createDirectories(config);
            Files.createDirectories(dir.resolve("bluemap"));
            Files.copy(
                    Path.of(System.getProperty("ahr.testClientJar")),
                    dir.resolve("bluemap/minecraft-client-26.3.jar"),
                    StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(
                    config.resolve("core.conf"),
                    "accept-download: false\n"
                        + "data: \"bluemap\"\n"
                        + "render-thread-count: 1\n"
                        + "metrics: false\n"
                        + "scan-for-mod-resources: false\n");
            Files.writeString(config.resolve("webserver.conf"), "enabled: false\n");
            Files.writeString(config.resolve("plugin.conf"), "skin-download: false\n");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    static void verify(ClientGameTestContext ctx, TestSingleplayerContext world) {
        ctx.waitFor(mc -> BlueMapAPI.getInstance().isPresent(), 12000);
        world.getServer()
                .waitFor(
                        s ->
                                BlueMapAPI.getInstance().get().getMaps().stream()
                                        .anyMatch(
                                                m ->
                                                        m.getMarkerSets()
                                                                .containsKey(BlueMapOutlines.SET)),
                        2400);
        world.getServer()
                .runOnServer(
                        s -> {
                            var api = BlueMapAPI.getInstance().orElseThrow();
                            var map =
                                    api.getWorld(s.overworld())
                                            .orElseThrow()
                                            .getMaps()
                                            .iterator()
                                            .next();
                            var set = map.getMarkerSets().get(BlueMapOutlines.SET);
                            var json = MarkerGson.INSTANCE.toJson(Map.of(BlueMapOutlines.SET, set));
                            if (!json.contains("ahrSurface")
                                    || !json.contains("sphere")
                                    || !json.contains("cylinder")
                                    || !json.contains("triangles"))
                                throw new AssertionError(
                                        "Missing 3D surface data in BlueMap markers");
                            try {
                                Path webRoot = api.getWebApp().getWebRoot();
                                if (!Files.exists(
                                        webRoot.resolve(
                                                "area-hints-reimagined/primitive-surfaces.js")))
                                    throw new AssertionError("Missing BlueMap web script");
                                Path report =
                                        FabricLoader.getInstance()
                                                .getGameDir()
                                                .resolve("bluemap-check");
                                Files.createDirectories(report);
                                Files.writeString(report.resolve("markers.json"), json);
                                Files.writeString(
                                        report.resolve("webroot.txt"),
                                        webRoot.toAbsolutePath().toString());
                                var files = AreaHints.world(s);
                                var flags = new com.google.gson.JsonObject();
                                flags.addProperty("blueMap", false);
                                files.saveSettings(
                                        Json.digest(files.settings().toString()),
                                        Json.object(files.settings(), "hints"),
                                        flags);
                                AreaHints.publish(s);
                                if (map.getMarkerSets().containsKey(BlueMapOutlines.SET))
                                    throw new AssertionError("Disabled BlueMap kept markers");
                                flags.remove("blueMap");
                                files.saveSettings(
                                        Json.digest(files.settings().toString()),
                                        Json.object(files.settings(), "hints"),
                                        flags);
                                AreaHints.publish(s);
                                if (!map.getMarkerSets().containsKey(BlueMapOutlines.SET))
                                    throw new AssertionError("Re-enabled BlueMap is empty");
                            } catch (IOException e) {
                                throw new AssertionError(e);
                            }
                        });
    }
}
