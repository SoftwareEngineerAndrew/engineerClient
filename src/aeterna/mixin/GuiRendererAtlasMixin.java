package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.aeterna.gui.GuiAtlasBatch;
import io.github.aeterna.gui.HudWaveStats;
import net.minecraft.client.gui.render.GuiItemAtlas;
import net.minecraft.client.gui.render.GuiRenderer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

// GUI item atlas, GuiRenderer side (main renderer and RetainedHudCache's capture renderer alike):
// - flush the frame's queued atlas slot draws (GuiItemAtlasBatchMixin) right after prepareItemElements' item loop, i.e.
//   before any atlas blit is drawn; hook = the single MutableBoolean.booleanValue() read that follows the loop
//   (zero-alloc ModifyExpressionValue, runs once per frame with items);
// - never create the atlas for fewer than GuiAtlasBatch.MIN_ATLAS_SLOTS slots (largest vanilla menu), so opening a big
//   container doesn't re-create the atlas and redraw every item in that frame.
// 26.3 bytecode verified with javap: prepareItemElements -> MutableBoolean.booleanValue()Z (once); prepareItemAtlas ->
// GuiItemAtlas.computeTextureSizeFor(II)I; private GuiItemAtlas itemAtlas.
@Mixin(GuiRenderer.class)
abstract class GuiRendererAtlasMixin {
   @Shadow
   private @Nullable GuiItemAtlas itemAtlas;

   @Shadow
   @org.spongepowered.asm.mixin.Final
   private net.minecraft.client.renderer.state.gui.GuiRenderState renderState;

   @ModifyExpressionValue(
      method = "prepareItemElements",
      at = @At(value = "INVOKE", target = "Lorg/apache/commons/lang3/mutable/MutableBoolean;booleanValue()Z")
   )
   private boolean aeterna$flushAtlasBatch(boolean hasOversizedItems) {
      GuiItemAtlas atlas = this.itemAtlas;
      if (atlas != null && ((GuiAtlasBatch.Holder)atlas).aeterna$pendingCount() > 0) {
         ((GuiAtlasBatch.Holder)atlas).aeterna$flushBatch();
      }
      return hasOversizedItems;
   }

   @ModifyArg(
      method = "prepareItemAtlas",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiItemAtlas;computeTextureSizeFor(II)I"),
      index = 1
   )
   private int aeterna$presizeAtlas(int requiredSlotCount) {
      // the HUD capture renderer only ever holds HUD items (hotbar, mod HUDs): no menu-sized atlas for it
      if (!HudWaveStats.atlasPresize || requiredSlotCount >= GuiAtlasBatch.MIN_ATLAS_SLOTS
         || io.github.aeterna.gui.RetainedHudCache.isCaptureState(this.renderState)) {
         return requiredSlotCount;
      }
      HudWaveStats.inc(HudWaveStats.ATLAS_PRESIZED);
      return GuiAtlasBatch.MIN_ATLAS_SLOTS;
   }
}
