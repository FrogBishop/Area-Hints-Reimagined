package io.github.imsng1019.ahr.mixin;

import net.fabricmc.loader.api.FabricLoader;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.*;

import java.util.*;

public final class MapMixinPlugin implements IMixinConfigPlugin {
    public boolean shouldApplyMixin(String target, String mixin) {
        return FabricLoader.getInstance()
                .isModLoaded(mixin.endsWith("WorldMapMixin") ? "xaeroworldmap" : "xaerominimap");
    }

    public void onLoad(String pkg) {}

    public String getRefMapperConfig() {
        return null;
    }

    public void acceptTargets(Set<String> mine, Set<String> others) {}

    public List<String> getMixins() {
        return null;
    }

    public void preApply(String target, ClassNode node, String name, IMixinInfo info) {}

    public void postApply(String target, ClassNode node, String name, IMixinInfo info) {}
}
