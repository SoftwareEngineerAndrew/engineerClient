package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.residency.EntityResident;
import java.lang.management.ManagementFactory;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhase;
import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState.LeashState;
import net.minecraft.client.renderer.entity.state.EntityRenderState.ShadowPiece;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives.Group;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

// Entity submit recording (a pose that changes every frame records every frame) and steady replay must allocate nothing once
// the record's buffers exist: the record owns its two call buffers, the calls, their poses and hints.
class SubmitReplayAllocTest {
   private static final int WARMUP = 20_000;
   private static final int FRAMES = 50_000;
   private static final int WINDOW = 10_000;

   static final class HolderState extends EntityRenderState implements SubmitHolder {
      SubmitReplay.@Nullable Record record;
      int poseVersion;

      @Override public SubmitReplay.@Nullable Record aeterna$submitRecord() { return this.record; }
      @Override public void aeterna$setSubmitRecord(SubmitReplay.@Nullable Record r) { this.record = r; }
      @Override public int aeterna$poseVersion() { return this.poseVersion; }
      @Override public void aeterna$bumpPoseVersion() { this.poseVersion++; }
      @Override public boolean aeterna$staticPose() { return true; }
      @Override public void aeterna$setStaticPose(boolean v) { }
      @Override public boolean aeterna$submitStatic() { return true; }
      @Override public void aeterna$setSubmitStatic(boolean v) { }
      @Override public boolean aeterna$liveRefresh() { return false; }
      @Override public void aeterna$setLiveRefresh(boolean v) { }
      @Override public @Nullable EntityResident aeterna$resident() { return null; }
      @Override public void aeterna$setResident(@Nullable EntityResident r) { }
      @Override public boolean aeterna$nametagVisible() { return true; }
      @Override public void aeterna$setNametagVisible(boolean v) { }
      @Override public boolean aeterna$nametagChecked() { return true; }
      @Override public boolean aeterna$nametagPartial() { return false; }
      @Override public void aeterna$setNametagPartial(boolean v) { }
      @Override public boolean aeterna$baseIsDiscrete() { return false; }
      @Override public void aeterna$setBaseIsDiscrete(boolean v) { }
   }

   static final class Sink implements SubmitNodeCollector {
      int items;
      int parts;
      @Nullable PoseStack lastItemPose;
      int @Nullable [] lastTints;

      @Override public OrderedSubmitNodeCollector order(int order) { return this; }
      @Override public void submitShadow(PoseStack p, float r, List<ShadowPiece> s) { }
      @Override public void submitNameTag(PoseStack p, @Nullable Vec3 a, int o, Component n, boolean s, int l, CameraRenderState c) { }
      @Override public void submitText(PoseStack p, float x, float y, FormattedCharSequence s, boolean d, DisplayMode m, int l, int c, int b, int o) { }
      @Override public void submitTextBackground(PoseStack p, float x0, float y0, float x1, float y1, int c, DisplayMode m, int l) { }
      @Override public void submitFlame(PoseStack p, EntityRenderState s, Quaternionf r) { }
      @Override public void submitLeash(PoseStack p, LeashState s) { }
      @Override public <S> void submitModel(Model<? super S> m, S s, PoseStack p, RenderType t, int l, int o, int c, @Nullable UvMapping u, int out) { }
      @Override public <S> void submitCrumblingOverlay(Model<? super S> m, S s, PoseStack p, RenderType t, int l, int o, int c, CrumblingOverlay co) { }
      @Override public void submitModelPart(ModelPart part, PoseStack p, RenderType t, int l, int o, @Nullable UvMapping u, int c, int out) { this.parts++; }
      @Override public void submitMovingBlock(PoseStack p, MovingBlockRenderState s, int o) { }
      @Override public void submitBlockModel(PoseStack p, RenderType t, List<BlockStateModelPart> parts, int[] tints, int l, int o, int out) { }
      @Override public void submitBreakingBlockModel(PoseStack p, List<BlockStateModelPart> parts, int progress, boolean b) { }
      @Override public void submitShapeOutline(PoseStack p, VoxelShape s, RenderType t, int c, float w, boolean a) { }
      @Override
      public void submitItem(PoseStack p, ItemDisplayContext ctx, int l, int o, int out, int[] tints, ItemQuads q, FoilType f) {
         this.items++;
         this.lastItemPose = p;
         this.lastTints = tints;
      }
      @Override public void submitCustomGeometry(PoseStack p, RenderType t, CustomGeometryRenderer r) { }
      @Override public void submitQuadParticleGroup(QuadParticleRenderState s) { }
      @Override public void submitGizmoPrimitives(Group g, CameraRenderState c, boolean onTop) { }
      @Override public <T extends SubmitNode> void submitCustom(SubmitRenderPhase<T> phase, T node) { }
   }

   private static final int[] TINTS = {0xFF00FF00, 0xFFFF0000};

   // Aeterna's static init reads the loader's config dir, which a headless test run never sets
   @BeforeAll
   static void loaderDirs() throws Exception {
      java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("aeterna-alloc-test");
      Object loader = net.fabricmc.loader.impl.FabricLoaderImpl.INSTANCE;
      for (String name : new String[]{"gameDir", "configDir"}) {
         java.lang.reflect.Field f = loader.getClass().getDeclaredField(name);
         f.setAccessible(true);
         if (f.get(loader) == null) {
            f.set(loader, dir);
         }
      }
   }

   // per-frame garbage shows in every window; a one-off JVM allocation on the test thread (seen once, ~64 KB, on CI) in only one
   private static long quietestWindow(Runnable frame) {
      long min = Long.MAX_VALUE;
      for (int w = 0; w < FRAMES / WINDOW; w++) {
         long b0 = allocated();
         for (int i = 0; i < WINDOW; i++) {
            frame.run();
         }
         min = Math.min(min, allocated() - b0);
      }
      return min;
   }

   private static long allocated() {
      return ((com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
   }

   // one entity submit as an armor stand with two held items, a part and a name tag records it
   private static void submitOnce(HolderState state, PoseStack pose, Sink sink, int[] tints) {
      SubmitNodeCollector target = SubmitReplay.beginRecord(state, pose, sink);
      try {
         target.submitItem(pose, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, 0xF000F0, 0, 0, tints, null, FoilType.NONE);
         pose.pushPose();
         pose.translate(0.25F, 0.5F, 0.0F);
         target.submitItem(pose, ItemDisplayContext.HEAD, 0xF000F0, 0, 0, tints, null, FoilType.NONE);
         pose.popPose();
         target.submitModelPart(null, pose, null, 0xF000F0, 0, null, -1, 0);
         assertSame(sink, SubmitReplay.redirectNameDisplay(target, pose));
      } finally {
         SubmitReplay.endRecord(state, pose);
      }
   }

   @Test
   void recordingEveryFrameAllocatesNothing() {
      HolderState state = new HolderState();
      PoseStack pose = new PoseStack();
      Sink sink = new Sink();
      int[] tints = TINTS.clone();
      for (int i = 0; i < WARMUP; i++) {
         SubmitReplay.newFrame();
         state.poseVersion++;
         submitOnce(state, pose, sink, tints);
      }
      long bytes = quietestWindow(() -> {
         SubmitReplay.newFrame();
         state.poseVersion++;
         submitOnce(state, pose, sink, tints);
      });
      System.out.printf(java.util.Locale.ROOT, "[SubmitReplayAlloc] record every frame: %.2f B/record%n", (double)bytes / WINDOW);
      assertTrue(bytes < WINDOW, bytes + " bytes over " + WINDOW + " recordings");
   }

   @Test
   void steadyReplayAllocatesNothingAndReplaysWhatWasRecorded() {
      HolderState state = new HolderState();
      PoseStack pose = new PoseStack();
      Sink sink = new Sink();
      int[] tints = TINTS.clone();
      int replays = 0;
      // seen, checking, ready: the third equal recording commits
      for (int i = 0; i < 3; i++) {
         SubmitReplay.newFrame();
         submitWithoutName(state, pose, sink, tints);
      }
      for (int i = 0; i < WARMUP; i++) {
         SubmitReplay.newFrame();
         if (SubmitReplay.tryReplay(null, state, pose, sink, null)) {
            replays++;
         }
      }
      assertEquals(WARMUP, replays, "ready record replays every frame");
      int items = sink.items;
      long bytes = quietestWindow(() -> {
         SubmitReplay.newFrame();
         SubmitReplay.tryReplay(null, state, pose, sink, null);
      });
      assertEquals(items + 2 * FRAMES, sink.items);
      assertTrue(sink.lastTints != null && java.util.Arrays.equals(TINTS, sink.lastTints));
      assertNotSame(tints, sink.lastTints, "replay hands vanilla the recorded copy, never the caller's array");
      System.out.printf(java.util.Locale.ROOT, "[SubmitReplayAlloc] steady replay: %.2f B/frame%n", (double)bytes / WINDOW);
      assertTrue(bytes < WINDOW, bytes + " bytes over " + WINDOW + " replays");
   }

   private static void submitWithoutName(HolderState state, PoseStack pose, Sink sink, int[] tints) {
      SubmitNodeCollector target = SubmitReplay.beginRecord(state, pose, sink);
      try {
         target.submitItem(pose, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, 0xF000F0, 0, 0, tints, null, FoilType.NONE);
         target.submitItem(pose, ItemDisplayContext.HEAD, 0xF000F0, 0, 0, tints, null, FoilType.NONE);
      } finally {
         SubmitReplay.endRecord(state, pose);
      }
   }

   // a recorded tint array is never written after it is handed out: a changed tint gets a new array, an equal one keeps the old
   @Test
   void reusedCallsNeverMutatePublishedTints() {
      HolderState state = new HolderState();
      PoseStack pose = new PoseStack();
      Sink sink = new Sink();
      int[] tints = TINTS.clone();
      for (int i = 0; i < 3; i++) {
         SubmitReplay.newFrame();
         submitWithoutName(state, pose, sink, tints);
      }
      SubmitReplay.newFrame();
      assertTrue(SubmitReplay.tryReplay(null, state, pose, sink, null));
      int[] published = sink.lastTints;
      for (int i = 0; i < 6; i++) {
         SubmitReplay.newFrame();
         state.poseVersion++;
         tints[0] = 0xFF000000 | i;
         submitWithoutName(state, pose, sink, tints);
      }
      assertTrue(java.util.Arrays.equals(TINTS, published), "a published tint array kept its contents");
   }
}
