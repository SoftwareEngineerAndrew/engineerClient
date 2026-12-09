package io.github.aeterna.mixin;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.aeterna.gui.GuiAtlasBatch;
import io.github.aeterna.gui.HudWaveStats;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.GuiItemAtlas;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Batched GUI item atlas uploads (GuiAtlasBatch): getOrUpdate queues EMPTY/STALE slot draws instead of running vanilla's
// per-slot submit -> prepareFrame -> render pass; GuiRendererAtlasMixin flushes the queue once per frame after the item
// loop (before anything samples the atlas). Same per-slot clears, pose, projection and lighting as vanilla drawToSlot;
// items are grouped per lighting setup (flat/3D), one prepare + one pass per group. Vanilla's per-slot render-type scissor
// is not applied inside a batch: atlas items are by construction within their 16x16 cell (GuiRenderer routes anything
// larger to OversizedItemRenderer). Toggle: Render Engine > HUD Engine > Batch Item Atlas.
// 26.3 members verified with javap: private void drawToSlot(int, int, boolean, ItemStackRenderState) (2 call sites in
// getOrUpdate), fields submitNodeStorage, featureRenderDispatcher, textureSize, slotTextureSize, texture, textureView,
// depthTexture, depthTextureView, poseStack, projection, projectionMatrixBuffer.
@Mixin(GuiItemAtlas.class)
abstract class GuiItemAtlasBatchMixin implements GuiAtlasBatch.Holder {
   @Shadow @Final private SubmitNodeStorage submitNodeStorage;
   @Shadow @Final private FeatureRenderDispatcher featureRenderDispatcher;
   @Shadow @Final private int textureSize;
   @Shadow @Final private int slotTextureSize;
   @Shadow @Final private GpuTexture texture;
   @Shadow @Final private GpuTextureView textureView;
   @Shadow @Final private GpuTexture depthTexture;
   @Shadow @Final private GpuTextureView depthTextureView;
   @Shadow @Final private PoseStack poseStack;
   @Shadow @Final private Projection projection;
   @Shadow @Final private ProjectionMatrixBuffer projectionMatrixBuffer;

   @Shadow
   private void drawToSlot(int slotX, int slotY, boolean clear, ItemStackRenderState item) {
   }

   @Unique
   private final GuiAtlasBatch aeterna$batch = new GuiAtlasBatch();

   @Redirect(
      method = "getOrUpdate",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiItemAtlas;drawToSlot(IIZLnet/minecraft/client/renderer/item/ItemStackRenderState;)V")
   )
   private void aeterna$queueSlotDraw(GuiItemAtlas self, int slotX, int slotY, boolean clear, ItemStackRenderState item) {
      if (HudWaveStats.atlasBatch) {
         this.aeterna$batch.add(slotX, slotY, clear, item);
      } else {
         HudWaveStats.inc(HudWaveStats.ATLAS_DIRECT_DRAWS);
         this.drawToSlot(slotX, slotY, clear, item);
      }
   }

   // safety net: anything queued outside GuiRenderer's item loop is drawn before the atlas is reused next frame
   @Inject(method = "endFrame", at = @At("HEAD"))
   private void aeterna$flushLate(CallbackInfo ci) {
      if (this.aeterna$batch.count > 0) {
         this.aeterna$flushBatch();
      }
   }

   @Inject(method = "close", at = @At("HEAD"))
   private void aeterna$dropBatch(CallbackInfo ci) {
      this.aeterna$batch.reset();
   }

   @Override
   public int aeterna$pendingCount() {
      return this.aeterna$batch.count;
   }

   @Override
   public void aeterna$flushBatch() {
      GuiAtlasBatch b = this.aeterna$batch;
      int n = b.count;
      if (n == 0) {
         return;
      }
      try {
         GpuDevice device = RenderSystem.getDevice();
         int size = this.slotTextureSize;
         for (int i = 0; i < n; i++) {
            if (b.clear[i]) {
               int left = b.x[i] * size;
               int bottom = b.y[i] * size + size;
               device.createCommandEncoder()
                  .clearColorAndDepthTextures(this.texture, GuiRenderer.CLEAR_COLOR, this.depthTexture, 0.0, left, this.textureSize - bottom, size, size, 0);
            }
         }
         this.projection.setupOrtho(-1000.0F, 1000.0F, this.textureSize, this.textureSize, true);
         RenderSystem.setProjectionMatrix(this.projectionMatrixBuffer.getBuffer(this.projection), ProjectionType.ORTHOGRAPHIC);
         int passes = 0;
         for (int group = 0; group < 2; group++) {
            boolean blockLight = group == 1;
            int submitted = 0;
            for (int i = 0; i < n; i++) {
               ItemStackRenderState item = b.items[i];
               if (item.usesBlockLight() != blockLight) {
                  continue;
               }
               int left = b.x[i] * size;
               int top = b.y[i] * size;
               this.poseStack.pushPose();
               this.poseStack.translate(left + size / 2.0F, top + size / 2.0F, 0.0F);
               this.poseStack.scale(size, -size, size);
               item.submit(this.poseStack, this.submitNodeStorage, 15728880, OverlayTexture.NO_OVERLAY, 0);
               this.poseStack.popPose();
               submitted++;
            }
            if (submitted == 0) {
               continue;
            }
            Minecraft.getInstance().gameRenderer.lighting().setupFor(blockLight ? Lighting.Entry.ITEMS_3D : Lighting.Entry.ITEMS_FLAT);
            try (FeatureRenderDispatcher.PreparedFrame frame = this.featureRenderDispatcher.prepareFrame(this.submitNodeStorage)) {
               try (RenderPass pass = device.createCommandEncoder()
                  .createRenderPass(() -> "Batched items to GUI item atlas", this.textureView, Optional.empty(), this.depthTextureView, OptionalDouble.empty())) {
                  RenderSystem.bindDefaultUniforms(pass);
                  FeatureRenderDispatcher.renderAllFeatures(pass, frame);
               }
            }
            passes++;
         }
         HudWaveStats.add(HudWaveStats.ATLAS_BATCHED_ITEMS, n);
         HudWaveStats.add(HudWaveStats.ATLAS_BATCH_PASSES, passes);
      } finally {
         b.reset();
      }
   }
}
