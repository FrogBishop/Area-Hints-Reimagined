package io.github.imsng1019.ahr.data;

import com.google.gson.JsonObject;

public enum MapIntegration {
    BLUE_MAP("blueMap"),
    WORLD_MAP("xaeroWorldMap"),
    MINIMAP("xaeroMinimap");

    public static final String FIELD = "mapOverlays";
    public final String key;

    MapIntegration(String key) {
        this.key = key;
    }

    public boolean enabled(JsonObject settings) {
        return read(Json.object(settings, FIELD));
    }

    public boolean read(JsonObject maps) {
        return !maps.has(key) || Json.bool(maps.get(key));
    }

    public static void validate(JsonObject maps) {
        for (var integration : values()) integration.read(maps);
    }
}
