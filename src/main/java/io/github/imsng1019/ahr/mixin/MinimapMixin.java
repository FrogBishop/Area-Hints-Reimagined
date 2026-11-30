package io.github.imsng1019.ahr.mixin;

import io.github.imsng1019.ahr.client.ClientMaps;
import io.github.imsng1019.ahr.data.MapIntegration;
import io.github.imsng1019.ahr.maps.MapViewport;

import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import xaero.common.graphics.CustomRenderTypes;
import xaero.hud.minimap.element.render.MinimapElementRenderInfo;
import xaero.hud.minimap.element.render.over.MinimapElementOverMapRendererHandler;
import xaero.lib.client.graphics.XaeroBufferProvider;

@Pseudo
@Mixin(
        targets = "xaero.hud.minimap.element.render.over.MinimapElementOverMapRendererHandler",
        remap = false)
abstract class MinimapMixin {
    @Shadow private double ps, pc, zoom;
    @Shadow private int halfViewW, halfViewH;
    @Shadow private boolean circle;

    @Inject(method = "beforeRender", at = @At("TAIL"))
    private void ahr$geometry(
            MinimapElementRenderInfo info, XaeroBufferProvider provider, CallbackInfo ci) {
        if (info.mapDimension == null) return;
        var parts =
                ClientMaps.shapes(
                        MapIntegration.MINIMAP, info.mapDimension.identifier().toString());
        if (parts.isEmpty()) return;
        var view =
                new MapViewport(
                        info.renderPos.x,
                        info.renderPos.z,
                        zoom,
                        ps,
                        pc,
                        halfViewW - 1,
                        halfViewH - 1,
                        circle);
        var matrix =
                ((MinimapElementOverMapRendererHandler) (Object) this)
                        .getGuiGraphics()
                        .pose()
                        .last()
                        .pose();
        ClientMaps.draw(
                parts,
                view,
                (x, y, r, b, color) -> {
                    var vertices = provider.getBuffer(CustomRenderTypes.MAP_CHUNK_OVERLAY);
                    vertices.addVertex(matrix, x, b, 0).setColor(color);
                    vertices.addVertex(matrix, r, b, 0).setColor(color);
                    vertices.addVertex(matrix, r, y, 0).setColor(color);
                    vertices.addVertex(matrix, x, y, 0).setColor(color);
                },
                (x, y, xx, yy, color) -> {
                    double length = Math.hypot(xx - x, yy - y);
                    if (length == 0) return;
                    float nx = (float) ((y - yy) / length * .75),
                            ny = (float) ((xx - x) / length * .75);
                    var vertices = provider.getBuffer(CustomRenderTypes.MAP_CHUNK_OVERLAY);
                    vertices.addVertex(matrix, (float) x + nx, (float) y + ny, 0).setColor(color);
                    vertices.addVertex(matrix, (float) xx + nx, (float) yy + ny, 0).setColor(color);
                    vertices.addVertex(matrix, (float) xx - nx, (float) yy - ny, 0).setColor(color);
                    vertices.addVertex(matrix, (float) x - nx, (float) y - ny, 0).setColor(color);
                });
        provider.endBatch(CustomRenderTypes.MAP_CHUNK_OVERLAY);
    }
}
