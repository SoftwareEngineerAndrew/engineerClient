package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.aeterna.gui.GuiAtlasBatch;
import io.github.aeterna.gui.GuiGlintReplay;
import io.github.aeterna.gui.GuiWaveStats;
import io.github.aeterna.gui.HudWaveStats;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.GuiItemAtlas;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Batched GUI item atlas draws. Vanilla's drawToSlot still runs, so other mods' hooks on it hold (Polydium's @WrapMethod sets
// GuiItemGlint.withoutFoil, read at LayerRenderState.submit). Only its prepareFrame + render pass are deferred: the submit goes
// into one storage per lighting setup, flushed by GuiRendererAtlasMixin after the item loop. The per-cell scissor is captured
// at prepare, so only items whose bounds prove it a no-op (GuiAtlasBatch.fitsCell) are deferred; the rest run as vanilla.
// 26.3 drawToSlot verified with javap: usesBlockLight()Z once (lighting choice, before submit), ItemStackRenderState.submit
// (PoseStack, SubmitNodeCollector, III) once, FeatureRenderDispatcher.prepareFrame once, CommandEncoder.createRenderPass
// (Supplier, GpuTextureView, Optional, GpuTextureView, OptionalDouble) once, RenderSystem.bindDefaultUniforms once,
// FeatureRenderDispatcher.renderAllFeatures once; the try-with-resources null-checks both resources before close().
// Animated (glinted) deferred cells submit into GuiGlintReplay's capture instead: replayed in the group's pass, handed on to the
// group storage (not replayable), or, when the capture holds more than item submits, drawn right here like unbatched vanilla.
@Mixin(GuiItemAtlas.class)
abstract class GuiItemAtlasBatchMixin implements GuiAtlasBatch.Holder {
   @Shadow @Final private FeatureRenderDispatcher featureRenderDispatcher;
   @Shadow @Final private int textureSize;
   @Shadow @Final private int slotTextureSize;
   @Shadow @Final private GpuTextureView textureView;
   @Shadow @Final private GpuTextureView depthTextureView;
   @Shadow @Final private Projection projection;
   @Shadow @Final private ProjectionMatrixBuffer projectionMatrixBuffer;

   @Unique
   private final GuiAtlasBatch aeterna$batch = new GuiAtlasBatch();
   @Unique
   private final SubmitNodeStorage[] aeterna$groups = new SubmitNodeStorage[2];
   // set per drawToSlot call (at its lighting choice), read by the wrappers below in the same call
   @Unique
   private boolean aeterna$deferring;
   @Unique
   private int aeterna$group;
   // this drawToSlot's submit goes to the glint capture (animated cell), cell in slots
   @Unique
   private boolean aeterna$capturing;
   @Unique
   private int aeterna$cellX;
   @Unique
   private int aeterna$cellY;
   @Unique
   private @Nullable GuiGlintReplay aeterna$glint;

   @ModifyExpressionValue(
      method = "drawToSlot",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/item/ItemStackRenderState;usesBlockLight()Z")
   )
   private boolean aeterna$decideDeferral(
      boolean blockLight, @Local(argsOnly = true, ordinal = 0) int x, @Local(argsOnly = true, ordinal = 1) int y,
      @Local(argsOnly = true) ItemStackRenderState item
   ) {
      this.aeterna$deferring = false;
      this.aeterna$capturing = false;
      if (item.isAnimated()) {
         GuiWaveStats.inc(GuiWaveStats.ATLAS_ANIMATED);
      }
      if (!HudWaveStats.atlasBatch) {
         HudWaveStats.inc(HudWaveStats.ATLAS_DIRECT_DRAWS);
         GuiWaveStats.inc(GuiWaveStats.ATLAS_DIRECT);
         return blockLight;
      }
      ItemStackRenderStateAccessor acc = (ItemStackRenderStateAccessor)item;
      boolean allExtents = acc.aeterna$activeLayerCount() > 0;
      ItemStackRenderState.LayerRenderState[] layers = acc.aeterna$layers();
      for (int i = 0, n = acc.aeterna$activeLayerCount(); i < n && allExtents; i++) {
         allExtents = ((ItemLayerExtentsAccessor)(Object)layers[i]).aeterna$extents().get().length > 0;
      }
      if (!allExtents) {
         GuiWaveStats.inc(GuiWaveStats.ATLAS_NO_EXTENTS_FALLBACK);
         HudWaveStats.inc(HudWaveStats.ATLAS_DIRECT_DRAWS);
         return blockLight;
      }
      if (!GuiAtlasBatch.fitsCell(item.getModelBoundingBox(), this.slotTextureSize, true)) {
         GuiWaveStats.inc(GuiWaveStats.ATLAS_BOUNDS_FALLBACK);
         HudWaveStats.inc(HudWaveStats.ATLAS_DIRECT_DRAWS);
         return blockLight;
      }
      this.aeterna$deferring = true;
      this.aeterna$group = blockLight ? GuiAtlasBatch.GROUP_3D : GuiAtlasBatch.GROUP_FLAT;
      if (item.isAnimated() && GuiWaveStats.atlasGlintReplay && GuiGlintReplay.gateOpen()) {
         this.aeterna$capturing = true;
         this.aeterna$cellX = x;
         this.aeterna$cellY = y;
      }
      return blockLight;
   }

   @ModifyArg(
      method = "drawToSlot",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/item/ItemStackRenderState;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"
      ),
      index = 1
   )
   private SubmitNodeCollector aeterna$routeSubmit(SubmitNodeCollector collector) {
      if (!this.aeterna$deferring) {
         return collector;
      }
      if (this.aeterna$capturing) {
         GuiGlintReplay glint = this.aeterna$glint;
         if (glint == null) {
            glint = new GuiGlintReplay(this.textureSize, this.slotTextureSize);
            this.aeterna$glint = glint;
         } else if (!glint.capture.storageEmpty()) {
            // a submit that threw mid-way last time
            this.aeterna$drain(glint.capture);
         }
         return glint.begin();
      }
      return this.aeterna$deferInto(this.aeterna$group);
   }

   @Unique
   private SubmitNodeStorage aeterna$deferInto(int g) {
      this.aeterna$batch.add(g);
      GuiWaveStats.inc(GuiWaveStats.ATLAS_DEFERRED);
      return this.aeterna$groupStorage(g);
   }

   @Unique
   private SubmitNodeStorage aeterna$groupStorage(int g) {
      SubmitNodeStorage s = this.aeterna$groups[g];
      if (s == null) {
         s = new SubmitNodeStorage();
         this.aeterna$groups[g] = s;
      }
      return s;
   }

   // deferred: no per-slot prepare (its storage is empty, the submit went to the group storage); null is closed-checked by vanilla
   @WrapOperation(
      method = "drawToSlot",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"
      )
   )
   private FeatureRenderDispatcher.PreparedFrame aeterna$deferPrepare(
      FeatureRenderDispatcher dispatcher, SubmitNodeStorage storage, Operation<FeatureRenderDispatcher.PreparedFrame> original
   ) {
      if (this.aeterna$capturing && this.aeterna$deferring) {
         this.aeterna$capturing = false;
         GuiGlintReplay glint = this.aeterna$glint;
         int g = this.aeterna$group;
         switch (glint.end(this.aeterna$cellX, this.aeterna$cellY, g, this.aeterna$groupStorage(g))) {
            case GuiGlintReplay.REPLAYED -> this.aeterna$batch.addReplay(g);
            case GuiGlintReplay.DEFERRED -> this.aeterna$deferInto(g);
            default -> {
               // the capture holds more than item submits: drawn exactly as vanilla's unbatched drawToSlot draws it
               this.aeterna$deferring = false;
               return original.call(dispatcher, glint.capture);
            }
         }
         return null;
      }
      return this.aeterna$deferring ? null : original.call(dispatcher, storage);
   }

   @WrapOperation(
      method = "drawToSlot",
      at = @At(
         value = "INVOKE",
         target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/renderpearl/api/commands/RenderPass;"
      )
   )
   private RenderPass aeterna$deferPass(
      CommandEncoder encoder, Supplier<String> label, GpuTextureView color, Optional<Vector4fc> clearColor, GpuTextureView depth,
      OptionalDouble clearDepth, Operation<RenderPass> original
   ) {
      return this.aeterna$deferring ? null : original.call(encoder, label, color, clearColor, depth, clearDepth);
   }

   @WrapWithCondition(
      method = "drawToSlot",
      at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;bindDefaultUniforms(Lcom/mojang/renderpearl/api/commands/RenderPass;)V")
   )
   private boolean aeterna$skipBindWhenDeferred(RenderPass pass) {
      return !this.aeterna$deferring;
   }

   @WrapWithCondition(
      method = "drawToSlot",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;renderAllFeatures(Lcom/mojang/renderpearl/api/commands/RenderPass;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;)V"
      )
   )
   private boolean aeterna$skipRenderWhenDeferred(RenderPass pass, FeatureRenderDispatcher.PreparedFrame frame) {
      boolean run = !this.aeterna$deferring;
      this.aeterna$deferring = false;
      return run;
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
      this.aeterna$deferring = false;
      this.aeterna$capturing = false;
      // drain what a failed frame may have left (prepare drains the storage; nothing is drawn)
      for (int g = 0; g < 2; g++) {
         SubmitNodeStorage s = this.aeterna$groups[g];
         if (s != null) {
            this.aeterna$drain(s);
            this.aeterna$groups[g] = null;
         }
      }
      GuiGlintReplay glint = this.aeterna$glint;
      if (glint != null) {
         if (!glint.capture.storageEmpty()) {
            this.aeterna$drain(glint.capture);
         }
         glint.close();
         this.aeterna$glint = null;
      }
   }

   @Unique
   private void aeterna$drain(SubmitNodeStorage s) {
      try (FeatureRenderDispatcher.PreparedFrame frame = this.featureRenderDispatcher.prepareFrame(s)) {
         // drained
      } catch (RuntimeException e) {
         io.github.aeterna.Aeterna.LOG.warn("[GUI][ATLAS_BATCH] drain failed: {}", e.toString());
      }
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
      int passes = 0;
      try {
         // same projection drawToSlot set per slot; scissor stays off (every batched item provably fits its cell)
         this.projection.setupOrtho(-1000.0F, 1000.0F, this.textureSize, this.textureSize, true);
         RenderSystem.setProjectionMatrix(this.projectionMatrixBuffer.getBuffer(this.projection), ProjectionType.ORTHOGRAPHIC);
         GuiGlintReplay glint = this.aeterna$glint;
         for (int g = 0; g < 2; g++) {
            SubmitNodeStorage s = this.aeterna$groups[g];
            boolean items = b.groupCount[g] > 0 && s != null;
            boolean replays = b.replayCount[g] > 0 && glint != null;
            if (!items && !replays) {
               continue;
            }
            Minecraft.getInstance().gameRenderer.lighting().setupFor(g == GuiAtlasBatch.GROUP_3D ? Lighting.Entry.ITEMS_3D : Lighting.Entry.ITEMS_FLAT);
            try (
               FeatureRenderDispatcher.PreparedFrame frame = items ? this.featureRenderDispatcher.prepareFrame(s) : null
            ) {
               if (replays) {
                  glint.prepare(g);
               }
               try (
                  RenderPass pass = RenderSystem.getDevice()
                     .createCommandEncoder()
                     .createRenderPass(() -> "Batched items to GUI item atlas", this.textureView, Optional.empty(), this.depthTextureView, OptionalDouble.empty())
               ) {
                  RenderSystem.bindDefaultUniforms(pass);
                  if (frame != null) {
                     FeatureRenderDispatcher.renderAllFeatures(pass, frame);
                  }
                  if (replays) {
                     glint.draw(pass, g);
                  }
               }
            }
            passes++;
         }
         HudWaveStats.add(HudWaveStats.ATLAS_BATCHED_ITEMS, n);
         HudWaveStats.add(HudWaveStats.ATLAS_BATCH_PASSES, passes);
         GuiWaveStats.add(GuiWaveStats.ATLAS_FLUSH_PASSES, passes);
      } finally {
         b.reset();
         this.aeterna$deferring = false;
         if (this.aeterna$glint != null) {
            this.aeterna$glint.clearQueue();
         }
      }
   }
}
