package io.github.aeterna.gui;

import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.RenderPipelines;

// Q17: clears a retained HUD target's tiles inside a GUI pass. The GUI colour shader discards alpha-0 fragments, so the quad is
// drawn opaque with blend factors ZERO/ZERO: every covered pixel (colour and alpha) becomes exactly 0, like the target clear.
public final class HudPipelines {
   public static final RenderPipeline TILE_CLEAR = RenderPipelines.register(
      RenderPipeline.builder(RenderPipelines.GUI_SNIPPET)
         .withLocation("engineerclient/hud_tile_clear")
         .withColorTargetState(new ColorTargetState(new BlendFunction(BlendFactor.ZERO, BlendFactor.ZERO)))
         .build()
   );

   private HudPipelines() {
   }
}
