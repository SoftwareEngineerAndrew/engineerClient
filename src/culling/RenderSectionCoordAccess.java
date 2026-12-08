package com.engineerclient.culling;

// Duck interface for Sodium RenderSection chunk coordinates without compile-time Sodium dependency.
// Must live OUTSIDE com.engineerclient.mixin.* because SpongePowered Mixin forbids loading non-mixin classes from mixin packages.
public interface RenderSectionCoordAccess {
    int ec$chunkX();
    int ec$chunkZ();
}
