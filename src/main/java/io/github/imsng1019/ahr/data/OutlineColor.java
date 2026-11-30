package io.github.imsng1019.ahr.data;

import com.google.gson.JsonObject;

import java.util.HexFormat;

/** JSON uses six RGB digits. Rendered outlines are opaque ARGB. */
public final class OutlineColor {
    public static final String KEY = "outlineColor";
    public static final int DEFAULT = 0xfff9fffe;
    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    private OutlineColor() {}

    public static Integer read(JsonObject object) {
        return object.has(KEY) ? parse(Json.string(object.get(KEY))) : null;
    }

    public static int parse(String value) {
        if (value.length() != 7 || value.charAt(0) != '#')
            throw new IllegalArgumentException("Expected outlineColor in #RRGGBB format");
        return 0xff000000 | HexFormat.fromHexDigits(value, 1, 7);
    }

    public static String format(int argb) {
        return "#" + HEX.toHexDigits(argb, 6);
    }

    public static int resolve(Integer override, int fallback) {
        return override == null ? fallback : override;
    }
}
