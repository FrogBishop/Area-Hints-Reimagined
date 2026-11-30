package io.github.imsng1019.ahr.client;

import static io.github.imsng1019.ahr.client.MenuPage.tr;

import com.google.gson.JsonObject;

import io.github.imsng1019.ahr.data.OutlineColor;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.DyeColor;

final class OutlineColorPicker {
    private OutlineColorPicker() {}

    static void button(MenuPage owner, JsonObject properties, int fallback, boolean regional) {
        Integer selected = OutlineColor.read(properties);
        int effective = OutlineColor.resolve(selected, fallback);
        Component value = Component.literal(OutlineColor.format(effective));
        if (selected == null) value = tr(regional ? "globalValue" : "defaultValue", value);
        owner.button(
                tr("outlineColorValue", swatch(effective, value)),
                () -> open(owner, properties, fallback, regional));
    }

    private static void open(
            MenuPage owner, JsonObject properties, int fallback, boolean regional) {
        String initial =
                properties.has(OutlineColor.KEY)
                        ? properties.get(OutlineColor.KEY).getAsString()
                        : "";
        String[] custom = {initial};
        var picker =
                new MenuPage(
                        tr("outlineColor"),
                        () -> {
                            String input = custom[0].strip();
                            if (input.isEmpty()) properties.remove(OutlineColor.KEY);
                            else if (!input.equals(initial)) {
                                try {
                                    properties.addProperty(
                                            OutlineColor.KEY,
                                            OutlineColor.format(OutlineColor.parse(input)));
                                } catch (IllegalArgumentException e) {
                                    throw new IllegalArgumentException(
                                            tr("invalidOutlineColor").getString(), e);
                                }
                            }
                            owner.show();
                        });
        picker.field(
                tr("customOutlineColor"),
                initial,
                Component.literal(OutlineColor.format(fallback)),
                text -> custom[0] = text);
        picker.button(
                swatch(fallback, tr(regional ? "useGlobalOutlineColor" : "defaultOutlineColor")),
                () -> {
                    properties.remove(OutlineColor.KEY);
                    owner.show();
                });
        for (DyeColor dye : DyeColor.VALUES) {
            int color = dye.getTextureDiffuseColor();
            String hex = OutlineColor.format(color);
            var label =
                    Component.translatable("color.minecraft." + dye.getName()).append("  " + hex);
            picker.button(
                    swatch(color, label),
                    () -> {
                        properties.addProperty(OutlineColor.KEY, hex);
                        owner.show();
                    });
        }
        picker.show();
    }

    private static Component swatch(int color, Component label) {
        return Component.empty()
                .append(Component.literal("■").withColor(color & 0xffffff))
                .append("  ")
                .append(label);
    }
}
