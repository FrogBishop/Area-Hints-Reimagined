package io.github.imsng1019.ahr.client;

import static io.github.imsng1019.ahr.client.RegionGameTest.mod;

import com.mojang.blaze3d.platform.InputConstants;

import io.github.imsng1019.ahr.data.*;
import io.github.imsng1019.ahr.fabric.AreaHints;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.*;

import javax.imageio.ImageIO;

public final class MapIntegrationGameTest implements FabricClientGameTest {
    private static final String DIM = "minecraft:overworld";

    @Override
    public void runTest(ClientGameTestContext ctx) {
        boolean blue = FabricLoader.getInstance().isModLoaded("bluemap");
        if (blue) BlueMapGameCheck.prepare();
        var world = ctx.worldBuilder().create();
        try {
            ctx.waitFor(mc -> mc.player != null && mod().regions.ready, 1200);
            RegionGameTest.setLanguage(ctx, "zh_cn");
            SettingsFormsGameTest.click(
                    ctx, s -> s.equals(MenuPage.tr("worldSettings").getString()));
            ctx.takeScreenshot(
                    TestScreenshotOptions.of("map-world-settings-zh").disableCounterPrefix());
            SettingsFormsGameTest.back(ctx);
            ctx.runOnClient(mc -> mc.gui.setScreen(null));
            var center = ctx.computeOnClient(mc -> AreaHintsClient.point());
            var fields =
                    Json.parse(
                                    """
                                    {"name":{"fallback":"Observatory","translations":{"zh_cn":"天文台"}},"outlineColor":"#FF00CC",
                                     "predicate":{"primitives":[{"sphere":{"center":[%d,80,%d],"radiusSquared":144}},
                                     {"cylinder":{"center":[%d,%d],"y":[60,74],"radiusSquared":36}}],"expression":"0"}}
                                    """
                                            .formatted(
                                                    center.x(), center.z(), center.x(), center.z()))
                            .getAsJsonObject();
            world.getServer()
                    .runOnServer(
                            s -> {
                                try {
                                    AreaHints.world(s)
                                            .edit(
                                                    DIM,
                                                    null,
                                                    r ->
                                                            WorldFiles.put(
                                                                    r,
                                                                    null,
                                                                    java.util.List.of(
                                                                            "Observatory"),
                                                                    fields));
                                } catch (java.io.IOException e) {
                                    throw new AssertionError(e);
                                }
                                var shapes =
                                        Json.parse(
                                                        """
                                                        {"name":{"fallback":"Courtyard","translations":{"zh_cn":"庭院"}},"outlineColor":"#80C71F",
                                                        "predicate":{"primitives":[
                                                        {"prism":{"y":[68,82],"insideAtInfinity":false,"vertices":[[14,-8],[30,-8],[30,8],[14,8],[14,-8],[18,-4],[25,-4],[25,4],[18,4],[18,-4],[14,-8]]}},
                                                        {"polyhedron":{"insideAtInfinity":false,"vertices":[[-25,68,-5],[-15,68,-5],[-20,68,5],[-20,86,0]],
                                                          "faces":[[0,1,2],[0,1,3],[2,1,3],[0,2,3]]}}],"expression":"0|1"}}
                                                        """)
                                                .getAsJsonObject();
                                try {
                                    AreaHints.world(s)
                                            .edit(
                                                    DIM,
                                                    null,
                                                    r ->
                                                            WorldFiles.put(
                                                                    r,
                                                                    null,
                                                                    java.util.List.of("Courtyard"),
                                                                    shapes));
                                } catch (java.io.IOException e) {
                                    throw new AssertionError(e);
                                }
                                AreaHints.publish(s);
                            });
            ctx.waitFor(
                    mc ->
                            mod().regions.ready
                                    && mod().regions
                                            .dimension(DIM)
                                            .tree()
                                            .root
                                            .children
                                            .containsKey("Observatory"));
            world.getConnection().waitForChunksRender();
            if (blue) BlueMapGameCheck.verify(ctx, world);
            var loader = FabricLoader.getInstance();
            if (loader.isModLoaded("xaerominimap")) {
                var on = capture(ctx, "xaero-minimap-on", true);
                setting(world, MapIntegration.MINIMAP, false);
                ctx.waitFor(mc -> !MapIntegration.MINIMAP.enabled(mod().regions.settings));
                var off = capture(ctx, "xaero-minimap-off", false);
                if (colorPixels(on) <= colorPixels(off) + 12)
                    throw new AssertionError("Minimap toggle did not change the map");
                verifyFill(on, off, true);
            }
            if (loader.isModLoaded("xaeroworldmap")) {
                ctx.getInput().pressKey(InputConstants.KEY_M);
                ctx.waitFor(
                        mc ->
                                mc.gui.screen() != null
                                        && mc.gui
                                                .screen()
                                                .getClass()
                                                .getName()
                                                .equals("xaero.map.gui.GuiMap"),
                        300);
                var size =
                        ctx.computeOnClient(
                                mc ->
                                        new int[] {
                                            mc.getWindow().getScreenWidth(),
                                            mc.getWindow().getScreenHeight()
                                        });
                ctx.getInput().setCursorPos(size[0] / 2.0 + 1, size[1] / 2.0 + 1);
                var on = capture(ctx, "xaero-world-map-on", true);
                setting(world, MapIntegration.WORLD_MAP, false);
                ctx.waitFor(mc -> !MapIntegration.WORLD_MAP.enabled(mod().regions.settings));
                var off = capture(ctx, "xaero-world-map-off", false);
                if (colorPixels(on) <= colorPixels(off) + 12)
                    throw new AssertionError("World Map toggle did not change the map");
                verifyFill(on, off, false);
                ctx.runOnClient(mc -> mc.gui.screen().onClose());
            }
            AreaHints.LOG.info("Map integration assertions passed");
        } catch (RuntimeException | AssertionError e) {
            AreaHints.LOG.error("Map integration assertion failed", e);
            throw e;
        } finally {
            // Xaero finishes its map writer during disconnect. Stop the integrated
            // server on its own thread before Fabric synchronizes client teardown.
            world.getServer().runOnServer(s -> s.halt(false));
            ctx.waitFor(mc -> mc.level == null && mc.getSingleplayerServer() == null, 1200);
            ctx.setScreen(net.minecraft.client.gui.screens.TitleScreen::new);
        }
    }

    private static void setting(
            TestSingleplayerContext world, MapIntegration target, boolean value) {
        world.getServer()
                .runOnServer(
                        s -> {
                            var files = AreaHints.world(s);
                            var maps =
                                    Json.object(files.settings(), MapIntegration.FIELD).deepCopy();
                            maps.addProperty(target.key, value);
                            try {
                                files.saveSettings(
                                        Json.digest(files.settings().toString()),
                                        Json.object(files.settings(), "hints"),
                                        maps);
                            } catch (java.io.IOException e) {
                                throw new AssertionError(e);
                            }
                            AreaHints.publish(s);
                        });
    }

    private static Path capture(ClientGameTestContext ctx, String name, boolean visible) {
        var options = TestScreenshotOptions.of(name).disableCounterPrefix();
        for (int i = 0; i < 60; i++) {
            ctx.waitTicks(5);
            var file = ctx.takeScreenshot(options);
            int count = colorPixels(file);
            if (visible ? count > 25 : count < 8) return file;
        }
        throw new AssertionError("Unexpected outline pixels in " + name);
    }

    private static int colorPixels(Path file) {
        try {
            var image = ImageIO.read(file.toFile());
            int n = 0;
            for (int y = 0; y < image.getHeight(); y++)
                for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y);
                    if (((rgb >> 16) & 255) > 225
                            && ((rgb >> 8) & 255) < 25
                            && Math.abs((rgb & 255) - 204) < 26) n++;
                }
            return n;
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void verifyFill(Path on, Path off, boolean mini) {
        try {
            var a = ImageIO.read(on.toFile());
            var b = ImageIO.read(off.toFile());
            // Look inside the map, away from the world map's hover card.
            int extent = mini ? Math.min(a.getWidth() / 3, 155) : a.getWidth();
            int first = mini ? 0 : a.getHeight() / 3,
                    last = mini ? Math.min(a.getHeight(), 155) : a.getHeight();
            int count = 0;
            for (int y = first; y < last; y++)
                for (int x = 0; x < extent; x++) {
                    int p = a.getRGB(x, y), q = b.getRGB(x, y);
                    int red = (p >> 16) & 255, green = (p >> 8) & 255;
                    if (red < 220
                            && red > ((q >> 16) & 255) + 15
                            && green <= ((q >> 8) & 255) + 3
                            && (p & 255) > (q & 255) + 15) count++;
                }
            if (count < (mini ? 12 : 70))
                throw new AssertionError(
                        "Missing translucent fill in " + on + " (" + count + " pixels)");
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }
}
