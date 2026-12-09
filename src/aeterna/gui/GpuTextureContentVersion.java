package io.github.aeterna.gui;

// Per-texture write counter (mixed into BaseGpuTexture). Bumped by every write that goes through FrontendCommandEncoder
// (uploads, copies, clears, render passes targeting it), so a retained HUD capture that samples a texture whose pixels
// changed in place (minimap textures, mod framebuffers) never compares equal to the previous capture.
public interface GpuTextureContentVersion {
   int aeterna$contentVersion();

   void aeterna$bumpContentVersion();
}
