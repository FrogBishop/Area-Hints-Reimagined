package io.github.imsng1019.ahr.client;

import io.github.imsng1019.ahr.maps.MapShape;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.*;

/** Fit the centered hover card into the first free band below the map's own labels. */
public final class MapHoverPanel {
    private record Box(int left, int top, int right, int bottom) {}

    private final List<Box> occupied = new ArrayList<>();
    private List<MapShape> previous = List.of();
    private List<MapShape> lastShapes;
    private int lastX, lastZ;
    private long since;

    public void begin() {
        occupied.clear();
    }

    public void reset() {
        previous = List.of();
        lastShapes = null;
    }

    public void reserve(int x, int y, int width, int height) {
        occupied.add(new Box(x, y, x + width, y + height));
    }

    public void draw(
            Screen screen,
            GuiGraphicsExtractor g,
            List<MapShape> shapes,
            int worldX,
            int worldZ,
            int mouseX,
            int mouseY) {
        for (var widget : screen.children())
            if (widget instanceof AbstractWidget w && w.visible) {
                if (w.isMouseOver(mouseX, mouseY)) {
                    reset();
                    return;
                }
                reserve(w.getX() - 2, w.getY() - 2, w.getWidth() + 4, w.getHeight() + 4);
            }
        long now = System.nanoTime();
        if (shapes != lastShapes || worldX != lastX || worldZ != lastZ) {
            var selected = shapes.stream().filter(p -> p.covers(worldX, worldZ)).toList();
            if (!previous.equals(selected)) since = now;
            previous = selected;
            lastShapes = shapes;
            lastX = worldX;
            lastZ = worldZ;
        }
        var hits = previous;
        if (hits.isEmpty()) return;
        int index = (int) (((now - since) / 2_000_000_000L) % hits.size());
        var part = hits.get(index);
        var font = Minecraft.getInstance().font;
        Component label = ClientMaps.name(part);
        var detail = ClientMaps.detail(part).copy();
        if (hits.size() > 1)
            detail.append("  ")
                    .append(Component.translatable("ahr.map.overlap", index + 1, hits.size()));
        int maxWidth = screen.width - 16;
        if (maxWidth < 20) return;
        var rows = new ArrayList<>(font.split(label, maxWidth));
        rows.addAll(font.split(detail, maxWidth));
        int width = rows.stream().mapToInt(font::width).max().orElse(0) + 10;
        int height = rows.size() * font.lineHeight + 6;
        int center = screen.width / 2, left = center - width / 2, right = left + width, top = 3;
        for (var box : occupied.stream().sorted(Comparator.comparingInt(Box::top)).toList()) {
            if (left < box.right && right > box.left && top < box.bottom && top + height > box.top)
                top = box.bottom + 2;
        }
        if (top + height > screen.height - 14) return;
        g.nextStratum();
        g.fill(left, top, right, top + height, 0xde121212);
        g.fill(left, top, left + 2, top + height, ClientMaps.color(part));
        for (var row : rows) {
            g.centeredText(font, row, center, top + 3, 0xffffffff);
            top += font.lineHeight;
        }
    }
}
