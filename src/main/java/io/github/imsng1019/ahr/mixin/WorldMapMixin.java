package io.github.imsng1019.ahr.mixin;

import io.github.imsng1019.ahr.client.*;
import io.github.imsng1019.ahr.data.MapIntegration;
import io.github.imsng1019.ahr.maps.*;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

import xaero.map.gui.*;
import xaero.map.gui.dropdown.rightclick.GuiRightClickMenu;
import xaero.map.misc.Misc;

import java.util.*;

@Pseudo
@Mixin(targets = "xaero.map.gui.GuiMap", remap = false)
abstract class WorldMapMixin {
    @Shadow private double cameraX, cameraZ, scale, screenScale;
    @Shadow private ResourceKey<Level> mouseBlockDim;
    @Shadow private GuiRightClickMenu rightClickMenu;
    @Shadow private boolean overWaypointsMenu, overPlayersMenu, hopMenu;
    @Shadow public static boolean hiddenUI;
    @Unique private final MapHoverPanel ahr$hover = new MapHoverPanel();
    @Unique private List<MapShape> ahr$parts = List.of();
    @Unique private int ahr$x, ahr$z;

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void ahr$start(GuiGraphicsExtractor g, int mx, int my, float dt, CallbackInfo ci) {
        ahr$parts = List.of();
        ahr$hover.begin();
    }

    // This call is reached only for a loaded, accessible map. The map texture
    // is now attached to the GUI and Xaero has finished updating its camera.
    @Inject(
            method = "extractRenderState",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lxaero/map/graphics/ImprovedFramebuffer;bindDefaultFramebuffer(Lnet/minecraft/client/Minecraft;)V",
                            shift = At.Shift.AFTER))
    private void ahr$geometry(GuiGraphicsExtractor g, int mx, int my, float dt, CallbackInfo ci) {
        if (mouseBlockDim == null || !(scale > 0 && screenScale > 0)) return;
        ahr$parts =
                ClientMaps.shapes(MapIntegration.WORLD_MAP, mouseBlockDim.identifier().toString());
        if (ahr$parts.isEmpty()) return;
        var mc = Minecraft.getInstance();
        int halfW = mc.getWindow().getWidth() / 2, halfH = mc.getWindow().getHeight() / 2;
        double cx = halfW / screenScale, cy = halfH / screenScale;
        ahr$x = (int) Math.floor(cameraX + ((int) Misc.getMouseX(mc, false) - halfW) / scale);
        ahr$z = (int) Math.floor(cameraZ + ((int) Misc.getMouseY(mc, false) - halfH) / scale);
        var view = new MapViewport(cameraX, cameraZ, scale / screenScale, 1, 0, cx, cy, false);
        g.nextStratum();
        var pose = new org.joml.Matrix3x2f(g.pose()).translate((float) cx, (float) cy);
        var batch = new MapGuiBatch(pose, g.guiWidth(), g.guiHeight());
        ClientMaps.draw(ahr$parts, view, batch::fill, batch::line);
        if (!batch.empty()) mc.gameRenderer.gameRenderState().guiRenderState.addGuiElement(batch);
        g.nextStratum();
    }

    @ModifyArgs(
            method = "extractRenderState",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lxaero/map/graphics/MapRenderHelper;drawCenteredStringWithBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;Ljava/lang/String;IIIFFFF)V"))
    private void ahr$label(Args args) {
        if (ahr$parts.isEmpty()) return;
        Font font = args.get(1);
        String text = args.get(2);
        int x = args.get(3), y = args.get(4);
        int w = font.width(text);
        ahr$hover.reserve(x - w / 2 - 2, y - 2, w + 4, font.lineHeight + 4);
    }

    @ModifyArgs(
            method = "extractRenderState",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lxaero/map/graphics/MapRenderHelper;drawCenteredStringWithBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIFFFF)V"))
    private void ahr$component(Args args) {
        if (ahr$parts.isEmpty()) return;
        Font font = args.get(1);
        Component label = args.get(2);
        int x = args.get(3), y = args.get(4);
        int w = font.width(label);
        ahr$hover.reserve(x - w / 2 - 2, y - 2, w + 4, font.lineHeight + 4);
    }

    @ModifyArgs(
            method = "extractRenderState",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/gui/GuiGraphicsExtractor;centeredText(Lnet/minecraft/client/gui/Font;Ljava/lang/String;III)V"))
    private void ahr$debugCenter(Args args) {
        Font font = args.get(0);
        String label = args.get(1);
        int x = args.get(2), y = args.get(3);
        int w = font.width(label);
        ahr$hover.reserve(x - w / 2 - 2, y - 2, w + 4, font.lineHeight + 4);
    }

    @ModifyArgs(
            method = "extractRenderState",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Ljava/lang/String;III)V"))
    private void ahr$debugText(Args args) {
        Font font = args.get(0);
        String label = args.get(1);
        int x = args.get(2), y = args.get(3);
        ahr$hover.reserve(x - 2, y - 2, font.width(label) + 4, font.lineHeight + 4);
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void ahr$tooltip(GuiGraphicsExtractor g, int mx, int my, float dt, CallbackInfo ci) {
        if (ahr$parts.isEmpty()
                || hiddenUI
                || rightClickMenu != null
                || overWaypointsMenu
                || overPlayersMenu
                || hopMenu) {
            ahr$hover.reset();
            return;
        }
        var screen = (Screen) (Object) this;
        for (var child : screen.children())
            if (child instanceof xaero.lib.client.gui.widget.dropdown.DropDownWidget dropdown
                    && dropdown.visible
                    && !dropdown.isClosed()) {
                ahr$hover.reset();
                return;
            }
        ahr$hover.draw(screen, g, ahr$parts, ahr$x, ahr$z, mx, my);
    }
}
