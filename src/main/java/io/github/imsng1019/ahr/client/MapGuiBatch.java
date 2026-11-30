package io.github.imsng1019.ahr.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;

import org.joml.Matrix3x2f;

import java.util.*;

/** One ordered GUI submission for all filled spans and outlines on the full-screen map. */
public final class MapGuiBatch implements GuiElementRenderState {
    private record Quad(
            float ax,
            float ay,
            float bx,
            float by,
            float cx,
            float cy,
            float dx,
            float dy,
            int color) {}

    private final List<Quad> quads = new ArrayList<>();
    private final Matrix3x2f pose;
    private final ScreenRectangle bounds;

    public MapGuiBatch(Matrix3x2f pose, int width, int height) {
        this.pose = pose;
        bounds = new ScreenRectangle(0, 0, width, height);
    }

    public boolean empty() {
        return quads.isEmpty();
    }

    public void fill(int x, int y, int right, int bottom, int color) {
        quads.add(new Quad(x, bottom, right, bottom, right, y, x, y, color));
    }

    public void line(double x, double y, double xx, double yy, int color) {
        double length = Math.hypot(xx - x, yy - y);
        if (length == 0) return;
        float nx = (float) ((y - yy) / length * .5), ny = (float) ((xx - x) / length * .5);
        quads.add(
                new Quad(
                        (float) x + nx,
                        (float) y + ny,
                        (float) xx + nx,
                        (float) yy + ny,
                        (float) xx - nx,
                        (float) yy - ny,
                        (float) x - nx,
                        (float) y - ny,
                        color));
    }

    public RenderPipeline pipeline() {
        return RenderPipelines.GUI;
    }

    public TextureSetup textureSetup() {
        return TextureSetup.noTexture();
    }

    public ScreenRectangle bounds() {
        return bounds;
    }

    public ScreenRectangle scissorArea() {
        return bounds;
    }

    public void buildVertices(VertexConsumer out) {
        for (var q : quads) {
            out.addVertexWith2DPose(pose, q.ax, q.ay).setColor(q.color);
            out.addVertexWith2DPose(pose, q.bx, q.by).setColor(q.color);
            out.addVertexWith2DPose(pose, q.cx, q.cy).setColor(q.color);
            out.addVertexWith2DPose(pose, q.dx, q.dy).setColor(q.color);
        }
    }
}
