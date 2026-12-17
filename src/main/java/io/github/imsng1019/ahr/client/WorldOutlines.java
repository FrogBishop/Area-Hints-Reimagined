package io.github.imsng1019.ahr.client;

import io.github.imsng1019.ahr.data.OutlineColor;
import io.github.imsng1019.ahr.data.RegionTree;
import io.github.imsng1019.ahr.geometry.Point;

import net.fabricmc.fabric.api.client.rendering.v1.FabricRenderState;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.*;

final class WorldOutlines {
    private static final int MARK = 0xffffc252, NEXT_MARK = 0xffffe9a9;
    private static final RenderStateDataKey<OutlineFrame.Geometry> GEOMETRY =
            RenderStateDataKey.create();

    private record Region(RegionTree.Node node, List<PrimitiveOutline> parts) {}

    private final List<Region> regions = new ArrayList<>();
    private RegionTree source;

    void register(AreaHintsClient client, KeyMapping markCrosshair) {
        LevelExtractionEvents.END_EXTRACTION.register(
                ctx -> {
                    var state = (FabricRenderState) ctx.levelState();
                    if (!client.settings.showOutlines()) {
                        clear();
                        state.setData(GEOMETRY, null);
                        return;
                    }
                    String dimension = ctx.level().dimension().identifier().toString();
                    var tree =
                            client.regions.ready
                                    ? client.regions.dimension(dimension).tree()
                                    : null;
                    var editing = client.editor.outline(dimension);
                    var mc = Minecraft.getInstance();
                    var frame =
                            new OutlineFrame(
                                    ctx.camera().position(),
                                    16.0 * mc.options.getEffectiveRenderDistance());
                    collect(
                            frame,
                            tree,
                            client.settings.outlineColor(),
                            editing,
                            editing != null
                                            && editing.marking
                                            && mc.player != null
                                            && mc.gui.screen() == null
                                    ? nextMark(mc, markCrosshair)
                                    : null);
                    state.setData(GEOMETRY, frame.snapshot());
                });
        LevelRenderEvents.BEFORE_GIZMOS.register(
                ctx -> {
                    var geometry = ((FabricRenderState) ctx.levelState()).getData(GEOMETRY);
                    if (geometry == null
                            || (geometry.faces().isEmpty() && geometry.lines().isEmpty())) return;
                    try (var ignored = ctx.levelRenderer().collectPerFrameRenderThreadGizmos()) {
                        if (!geometry.faces().isEmpty())
                            Gizmos.addGizmo(
                                    (sink, opacity) -> {
                                        for (var face : geometry.faces())
                                            sink.addQuad(
                                                    face.a(),
                                                    face.b(),
                                                    face.c(),
                                                    face.d(),
                                                    face.color());
                                    });
                        if (geometry.lines().isEmpty()) return;
                        Gizmos.addGizmo(
                                        (sink, opacity) -> {
                                            for (var line : geometry.lines())
                                                sink.addLine(
                                                        line.from(), line.to(), line.color(), 2f);
                                        })
                                .setAlwaysOnTop();
                    }
                });
    }

    private static Point nextMark(Minecraft mc, KeyMapping markCrosshair) {
        if (!markCrosshair.isUnbound()) return AreaHintsClient.crosshairPoint(mc.hitResult);
        if (mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            var pos = hit.getBlockPos();
            return new Point(pos.getX(), pos.getY(), pos.getZ());
        }
        return AreaHintsClient.point();
    }

    void clear() {
        source = null;
        regions.clear();
    }

    void collect(
            OutlineFrame frame, RegionTree tree, int globalColor, Editing editing, Point next) {
        if (source != tree) {
            clear();
            if (tree != null) index(tree.root);
            source = tree;
        }
        for (var region : regions) {
            if (editing != null && region.node.path.equals(editing.original)) continue;
            int color = OutlineColor.resolve(region.node.outlineColor, globalColor);
            for (var part : region.parts) part.draw(frame, color);
        }
        if (editing != null) editing.draw(frame, next, globalColor);
    }

    private void index(RegionTree.Node node) {
        if (node.predicate != null) {
            var parts = node.json.getAsJsonObject("predicate").getAsJsonArray("primitives");
            regions.add(
                    new Region(
                            node,
                            parts.asList().stream()
                                    .map(e -> PrimitiveOutline.read(e.getAsJsonObject()))
                                    .toList()));
        }
        node.children.values().forEach(this::index);
    }

    record Editing(
            List<String> original,
            Integer outlineColor,
            List<PrimitiveOutline> parts,
            int replaced,
            PrimitiveOutline active,
            List<Point> marks,
            boolean marking,
            boolean radial) {
        void draw(OutlineFrame f, Point next, int globalColor) {
            int color = OutlineColor.resolve(outlineColor, globalColor);
            for (int i = 0; i < parts.size(); i++) if (i != replaced) parts.get(i).draw(f, color);
            if (active != null) active.draw(f, color);
            if (!marking) return;
            for (var mark : marks) f.mark(mark, .21, MARK);
            if (active instanceof PrimitiveOutline.Prism prism && marks.size() == 2)
                guide(f, prism, marks.getFirst(), marks.getLast(), color);
            if (next == null || (radial && marks.size() >= 2)) return;
            f.mark(next, .14, NEXT_MARK);
            if (marks.isEmpty()) return;
            if (active instanceof PrimitiveOutline.Radial shape && shape.radius() == null) {
                var center = marks.getFirst();
                var measured = center.distanceSquared(next, shape.height() != null);
                new PrimitiveOutline.Radial(
                                center, shape.height(), Math.sqrt(measured.doubleValue()))
                        .draw(f, color);
            } else if (active instanceof PrimitiveOutline.Prism prism) {
                guide(f, prism, marks.getLast(), next, color);
                if (marks.size() > 1) guide(f, prism, next, marks.getFirst(), color);
            }
        }

        private void guide(
                OutlineFrame f, PrimitiveOutline.Prism prism, Point a, Point b, int color) {
            var edge = new PrimitiveOutline.Edge(a, b);
            for (double y : PrimitiveOutline.ringHeights(f, prism.height))
                edge.atHeight(f, y, color);
        }
    }
}
