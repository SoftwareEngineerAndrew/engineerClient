package io.github.aeterna.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.engineerclient.misc.ScoreboardLines;
import io.github.aeterna.ModCompat;
import io.github.aeterna.NameTagReplay;
import io.github.aeterna.ItemAppearanceCache;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.culling.NameTagVisibility;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.GpuRegionBatchManager.RegionCell;
import io.github.aeterna.gpu.GpuRetainedPool.PendingRetireEntry;
import io.github.aeterna.gui.GuiItemCache.InstanceEntry;
import io.github.aeterna.gui.GuiTextCache;
import io.github.aeterna.gui.RetainedHudCache;
import io.github.aeterna.latency.VirtualGuiCursor;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

class RetainedArchitectureTest {
   @Test
   void toEntityLocalShiftsCameraRelativeVerticesToEntityOrigin() {
      VertexFormat format = DefaultVertexFormat.ENTITY;
      int stride = format.getVertexSize();
      int posOffset = VertexReplay.positionOffset(format);
      byte[] src = new byte[stride];
      ByteBuffer buf = ByteBuffer.wrap(src).order(ByteOrder.nativeOrder());
      buf.putFloat(posOffset, 10.5F);
      buf.putFloat(posOffset + 4, 2.0F);
      buf.putFloat(posOffset + 8, -4.25F);

      byte[] local = RigidGpuBatchManager.toEntityLocal(src, format, 1, 100.0, 64.0, 200.0, 110.0, 65.0, 195.0);
      ByteBuffer out = ByteBuffer.wrap(local).order(ByteOrder.nativeOrder());
      assertEquals(0.5F, out.getFloat(posOffset), 1.0E-4F);
      assertEquals(1.0F, out.getFloat(posOffset + 4), 1.0E-4F);
      assertEquals(0.75F, out.getFloat(posOffset + 8), 1.0E-4F);
   }

   @Test
   void alignUpRespectsPageAlignment() {
      assertEquals(4096, GpuRetainedPool.alignUp(1));
      assertEquals(4096, GpuRetainedPool.alignUp(4096));
      assertEquals(8192, GpuRetainedPool.alignUp(4097));
   }

   @Test
   void drainCompletedClosesOnlySignaledBuffers() {
      List<PendingRetireEntry> queue = new ArrayList<>();
      AtomicInteger signaled = new AtomicInteger(0);
      List<Object> closed = new ArrayList<>();

      queue.add(new PendingRetireEntry("inFlight", () -> signaled.get()));
      queue.add(new PendingRetireEntry("ready", () -> 1L));

      int firstPass = GpuRetainedPool.drainCompleted(queue, () -> 0L, closed::add);
      assertEquals(1, firstPass);
      assertEquals(List.of("ready"), closed);
      assertEquals(1, queue.size());

      signaled.set(1);
      int secondPass = GpuRetainedPool.drainCompleted(queue, () -> 0L, closed::add);
      assertEquals(1, secondPass);
      assertEquals(List.of("ready", "inFlight"), closed);
      assertTrue(queue.isEmpty());
   }

   @Test
   void regionCellAggregatesResidentBoundsAndNamedFlags() {
      long secKey = SectionPos.asLong(2, 4, -3);
      RegionCell cell = new RegionCell(secKey);
      assertEquals(32, cell.originX);
      assertEquals(64, cell.originY);
      assertEquals(-48, cell.originZ);

      StubResident a = new StubResident(secKey, 33.0, 64.0, -47.0, 34.0, 66.0, -46.0, false, false);
      StubResident b = new StubResident(secKey, 35.0, 65.0, -45.0, 36.5, 67.5, -43.5, true, false);
      cell.addResident(a);
      cell.addResident(b);
      cell.ensureBounds();

      assertEquals(33.0, cell.minX);
      assertEquals(64.0, cell.minY);
      assertEquals(-47.0, cell.minZ);
      assertEquals(36.5, cell.maxX);
      assertEquals(67.5, cell.maxY);
      assertEquals(-43.5, cell.maxZ);
      assertTrue(cell.hasNamedOrGlowing);

      cell.removeResident(b);
      cell.ensureBounds();
      assertEquals(34.0, cell.maxX);
      assertFalse(cell.hasNamedOrGlowing);
   }

   @Test
   void toRegionLocalShiftsSharedSnapshotToTargetEntityWorldSpace() {
      VertexFormat format = DefaultVertexFormat.ENTITY;
      int stride = format.getVertexSize();
      int posOffset = VertexReplay.positionOffset(format);
      byte[] captured = new byte[stride];
      // entity 1 vertex, entryPose=(10,2,-5), captureCam=(100,64,200)
      ByteBuffer.wrap(captured).order(ByteOrder.nativeOrder())
         .putFloat(posOffset, 10.5F)
         .putFloat(posOffset + 4, 2.25F)
         .putFloat(posOffset + 8, -5.75F);

      // entity 2 reuses snapshot: targetCam=(120,66,210), callPose=(20,1,3), entryPose=(10,2,-5);
      // world x = 120+20 = 140 (+0.5 model local = 140.5)
      double effCamX = 120.0 + 20.0 - 10.0;
      double effCamY = 66.0 + 1.0 - 2.0;
      double effCamZ = 210.0 + 3.0 - (-5.0);
      int cellOriginX = 128;
      int cellOriginY = 64;
      int cellOriginZ = 208;

      byte[] local = GpuRegionBatchManager.toRegionLocal(captured, format, 1, effCamX, effCamY, effCamZ, cellOriginX, cellOriginY, cellOriginZ);
      ByteBuffer out = ByteBuffer.wrap(local).order(ByteOrder.nativeOrder());
      assertEquals(12.5F, out.getFloat(posOffset), 1.0E-4F);
      assertEquals(3.25F, out.getFloat(posOffset + 4), 1.0E-4F);
      assertEquals(4.25F, out.getFloat(posOffset + 8), 1.0E-4F);
   }

   @Test
   void nameTagComputeDeltaReorientsCapturedVerticesWithoutDrift() {
      org.joml.Matrix4f oldPose = new org.joml.Matrix4f()
         .translate(10.0F, 5.0F, -3.0F)
         .rotateY(0.45F)
         .scale(-0.025F, -0.025F, 0.025F);
      org.joml.Matrix4f newPose = new org.joml.Matrix4f()
         .translate(12.5F, 6.25F, -4.5F)
         .rotateY(-1.2F)
         .rotateX(0.35F)
         .scale(-0.025F, -0.025F, 0.025F);

      org.joml.Vector3f local = new org.joml.Vector3f(42.0F, -8.0F, 0.03F);
      org.joml.Vector3f captured = oldPose.transformPosition(local, new org.joml.Vector3f());
      org.joml.Vector3f expected = newPose.transformPosition(local, new org.joml.Vector3f());

      org.joml.Matrix3f invOld = new org.joml.Matrix3f(oldPose).invert();
      org.joml.Matrix3f delta = new org.joml.Matrix3f();
      assertTrue(NameTagReplay.computeDelta(delta, invOld, newPose));

      float vx = captured.x - oldPose.m30();
      float vy = captured.y - oldPose.m31();
      float vz = captured.z - oldPose.m32();
      float rx = delta.m00 * vx + delta.m10 * vy + delta.m20 * vz + newPose.m30();
      float ry = delta.m01 * vx + delta.m11 * vy + delta.m21 * vz + newPose.m31();
      float rz = delta.m02 * vx + delta.m12 * vy + delta.m22 * vz + newPose.m32();

      assertEquals(expected.x, rx, 1.0E-4F);
      assertEquals(expected.y, ry, 1.0E-4F);
      assertEquals(expected.z, rz, 1.0E-4F);
   }

   @Test
   void regionCellAddResidentMarksDirtyAndDetachClearsStuckFlag() {
      long key = SectionPos.asLong(2, 4, -3);
      RegionCell cell = new RegionCell(key);
      AtomicInteger attachNullCount = new AtomicInteger(0);
      AtomicInteger attachCellCount = new AtomicInteger(0);

      ResidentEntry entry = new ResidentEntry() {
         @Override
         public long sectionKey() {
            return key;
         }

         @Override
         public double minX() {
            return 32.0;
         }

         @Override
         public double minY() {
            return 64.0;
         }

         @Override
         public double minZ() {
            return -48.0;
         }

         @Override
         public double maxX() {
            return 33.0;
         }

         @Override
         public double maxY() {
            return 66.0;
         }

         @Override
         public double maxZ() {
            return -47.0;
         }

         @Override
         public boolean isCulledByMods() {
            return false;
         }

         @Override
         public boolean hasNameTag() {
            return false;
         }

         @Override
         public boolean isGlowing() {
            return false;
         }

         @Override
         public boolean isReadyForGpu() {
            return false;
         }

         @Override
         public List<RegionDrawSlice> gpuSlices() {
            return List.of();
         }

         @Override
         public void attachCell(RegionCell attached) {
            if (attached == null) {
               attachNullCount.incrementAndGet();
            } else {
               attachCellCount.incrementAndGet();
            }
         }
      };

      cell.addResident(entry);
      assertTrue(cell.dirty);
      assertEquals(1, attachCellCount.get());

      cell.dirty = false;
      cell.boundsDirty = false;
      cell.addResident(entry);
      assertTrue(cell.dirty);
      assertTrue(cell.boundsDirty);
      assertEquals(2, attachCellCount.get());

      cell.retireAndDetach();
      assertEquals(1, attachNullCount.get());
      assertTrue(cell.residents().isEmpty());
   }

   @Test
   void isStarredNameDetectsDungeonStarSymbol() {
      assertTrue(NameTagVisibility.isStarredName(Component.literal("✯ Shadow Assassin 10M❤")));
      assertFalse(NameTagVisibility.isStarredName(Component.literal("Crypt Lurker 500k❤")));
      assertFalse(NameTagVisibility.isStarredName(null));
   }

   @Test
   void itemAppearanceReuseRequiresUnclearedMatchingResolution() {
      Object ctx = ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
      Object none = ItemDisplayContext.NONE;
      // recorded + not cleared since (state still carries the context) -> reuse
      assertTrue(ItemAppearanceCache.canReuse(false, false, ctx, true, ctx, ctx));
      // vanilla clear() between frames resets displayContext to NONE -> must re-resolve
      assertFalse(ItemAppearanceCache.canReuse(false, true, none, true, ctx, ctx));
      // no record (owner/time-dependent model, e.g. bow pull) -> always re-resolve
      assertFalse(ItemAppearanceCache.canReuse(false, false, ctx, false, null, ctx));
      // same stack asked for another context -> re-resolve
      assertFalse(ItemAppearanceCache.canReuse(false, false, ItemDisplayContext.HEAD, true, ItemDisplayContext.HEAD, ctx));
      // empty item: reuse only if the state is already cleared
      assertTrue(ItemAppearanceCache.canReuse(true, true, none, false, null, ctx));
      assertFalse(ItemAppearanceCache.canReuse(true, false, ctx, true, ctx, ctx));
   }

   @Test
   void liveNameTagAndLightRefreshOnlyWhenInputsChange() {
      // nothing changed, distance stays inside both ranges -> keep cached tag
      assertFalse(RenderStateCache.nameRefreshDue(false, false, 4, 4, 100.0, 120.0, 4096.0, 100.0 * 100.0));
      assertTrue(RenderStateCache.nameRefreshDue(true, false, 4, 4, 100.0, 120.0, 4096.0, 10000.0));
      assertTrue(RenderStateCache.nameRefreshDue(false, true, 4, 4, 100.0, 120.0, 4096.0, 10000.0));
      assertTrue(RenderStateCache.nameRefreshDue(false, false, 5, 4, 100.0, 120.0, 4096.0, 10000.0));
      // crossing the 64-block name range -> rebuild
      assertTrue(RenderStateCache.nameRefreshDue(false, false, 4, 4, 4000.0, 4200.0, 4096.0, 10000.0));

      assertFalse(RenderStateCache.lightRefreshDue(false, 42L, 42L));
      assertTrue(RenderStateCache.lightRefreshDue(false, 43L, 42L));
      assertTrue(RenderStateCache.lightRefreshDue(true, 42L, 42L));
   }

   @Test
   void hologramToAnchorLocalCentersVerticesAtZero() {
      VertexFormat format = DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP;
      int stride = format.getVertexSize();
      int posOffset = VertexReplay.positionOffset(format);
      byte[] src = new byte[stride];
      ByteBuffer.wrap(src).order(ByteOrder.nativeOrder())
         .putFloat(posOffset, 12.5F)
         .putFloat(posOffset + 4, -3.25F)
         .putFloat(posOffset + 8, 7.75F);

      byte[] local = HologramGpuBatchManager.toAnchorLocal(src, stride, posOffset, 1, 12.0F, -4.0F, 7.5F);
      ByteBuffer out = ByteBuffer.wrap(local).order(ByteOrder.nativeOrder());
      assertEquals(0.5F, out.getFloat(posOffset), 1.0E-4F);
      assertEquals(0.75F, out.getFloat(posOffset + 4), 1.0E-4F);
      assertEquals(0.25F, out.getFloat(posOffset + 8), 1.0E-4F);
   }

   @Test
   void itemToItemLocalInvertsPoseTranslationAndScale() {
      VertexFormat format = DefaultVertexFormat.ENTITY;
      int stride = format.getVertexSize();
      int posOffset = VertexReplay.positionOffset(format);
      byte[] src = new byte[stride];
      ByteBuffer.wrap(src).order(ByteOrder.nativeOrder())
         .putFloat(posOffset, 12.0F)
         .putFloat(posOffset + 4, 8.0F)
         .putFloat(posOffset + 8, -2.0F);

      Matrix4f pose = new Matrix4f().translation(10.0F, 4.0F, -6.0F).scale(2.0F);
      Matrix4f invPose = new Matrix4f(pose).invert();
      Matrix3f invNorm = new Matrix3f().identity();

      byte[] local = ItemGpuBatchManager.toItemLocal(src, stride, posOffset, -1, 1, invPose, invNorm);
      ByteBuffer out = ByteBuffer.wrap(local).order(ByteOrder.nativeOrder());
      assertEquals(1.0F, out.getFloat(posOffset), 1.0E-4F);
      assertEquals(2.0F, out.getFloat(posOffset + 4), 1.0E-4F);
      assertEquals(2.0F, out.getFloat(posOffset + 8), 1.0E-4F);
   }

   @Test
   void hudSchedulerNeverStarvesALayerBehindOneDirtyEveryFrame() {
      // layer 4 (engineer fast: coords/direction while moving) dirty every frame; layer 5 (chat/scoreboard) dirty once
      boolean[] dirty = new boolean[6];
      long[] since = new long[6];
      long now = 1_000L;
      dirty[4] = true;
      assertEquals(4, RetainedHudCache.pickLayerToRebuild(dirty, since, now));
      since[4] = 0L; // rebuilt
      now += 500L;
      dirty[5] = true; // chat line arrives
      assertEquals(4, RetainedHudCache.pickLayerToRebuild(dirty, since, now)); // both new this frame: z-order tie-break
      since[4] = 0L;
      now += 500L;
      // layer 4 dirty again, but chat has now waited longer -> chat wins
      assertEquals(5, RetainedHudCache.pickLayerToRebuild(dirty, since, now));
      // clean layers clear their stamp
      dirty[5] = false;
      RetainedHudCache.pickLayerToRebuild(dirty, since, now + 1L);
      assertEquals(0L, since[5]);
   }

   @Test
   void hudCapturesNeverFlushTheLiveGuiState() throws Exception {
      // A capture that flushes the live GUI state bakes whatever was queued live into the layer and drops it from the frame
      // (dark tint / POV feeds flickering in step with layer rebuilds while moving).
      String cache = Files.readString(Path.of("src/aeterna/gui/RetainedHudCache.java"));
      assertFalse(cache.contains("aeterna$getGuiRenderer().render()"), "layer captures must render through the capture GuiRenderer");
      assertTrue(cache.contains("captureRenderer(Minecraft.getInstance()).render()"));
      String dark = Files.readString(Path.of("src/mixin/DarkModeMixin.java"));
      assertEquals(2, dark.split("capturingLayer\\(\\) == RetainedHudCache.LAYER_NONE", -1).length - 1, "dark tint must be live-pass only");
   }

   @Test
   void noEntityPoseIsTimePaced() throws Exception {
      // Pose sampled at a different instant than position reads as jitter at uncapped FPS; nothing may pace it again.
      String src = Files.readString(Path.of("src/aeterna/RenderStateCache.java"));
      assertFalse(src.contains("RefreshRatePacer"), "RenderStateCache must not time-pace entity poses");
      assertFalse(Files.exists(Path.of("src/aeterna/RefreshRatePacer.java")));
   }

   @Test
   void vertexReplaySameVerticesHandlesExactAndTolerantMatches() {
      VertexFormat format = DefaultVertexFormat.ENTITY;
      int stride = format.getVertexSize();
      int posOffset = VertexReplay.positionOffset(format);
      byte[] a = new byte[stride];
      byte[] b = new byte[stride];
      ByteBuffer ba = ByteBuffer.wrap(a).order(ByteOrder.nativeOrder());
      ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.nativeOrder());
      ba.putFloat(posOffset, 1.0F);
      ba.putFloat(posOffset + 4, 2.0F);
      ba.putFloat(posOffset + 8, 3.0F);
      bb.putFloat(posOffset, 1.0F);
      bb.putFloat(posOffset + 4, 2.0F);
      bb.putFloat(posOffset + 8, 3.0F);

      assertTrue(VertexReplay.sameVertices(a, b, format, 1, 0.0F, 0.0F, 0.0F));
      bb.putFloat(posOffset, 1.00005F);
      assertTrue(VertexReplay.sameVertices(a, b, format, 1, 0.0F, 0.0F, 0.0F));
      bb.putFloat(posOffset, 1.1F);
      assertFalse(VertexReplay.sameVertices(a, b, format, 1, 0.0F, 0.0F, 0.0F));
   }

   @Test
   void gpuPassStateDeduplicatesAcrossManagersAndResetsTexturesOnPipelineSwitch() {
      AtomicInteger setPipelineCalls = new AtomicInteger();
      AtomicInteger setUniformCalls = new AtomicInteger();
      AtomicInteger setIndexCalls = new AtomicInteger();
      AtomicInteger bindTexCalls = new AtomicInteger();

      RenderPass pass = (RenderPass)Proxy.newProxyInstance(
         RenderPass.class.getClassLoader(),
         new Class<?>[]{RenderPass.class},
         (proxy, method, args) -> {
            switch (method.getName()) {
               case "setPipeline" -> setPipelineCalls.incrementAndGet();
               case "setUniform" -> setUniformCalls.incrementAndGet();
               case "setIndexBuffer" -> setIndexCalls.incrementAndGet();
            }
            return null;
         }
      );
      CompiledRenderPipeline p1 = (CompiledRenderPipeline)Proxy.newProxyInstance(
         CompiledRenderPipeline.class.getClassLoader(),
         new Class<?>[]{CompiledRenderPipeline.class},
         (proxy, method, args) -> method.getName().equals("isClosed") ? false : null
      );
      CompiledRenderPipeline p2 = (CompiledRenderPipeline)Proxy.newProxyInstance(
         CompiledRenderPipeline.class.getClassLoader(),
         new Class<?>[]{CompiledRenderPipeline.class},
         (proxy, method, args) -> method.getName().equals("isClosed") ? false : null
      );
      GpuBuffer ib1 = (GpuBuffer)Proxy.newProxyInstance(
         GpuBuffer.class.getClassLoader(),
         new Class<?>[]{GpuBuffer.class},
         (proxy, method, args) -> switch (method.getName()) {
            case "size" -> 64L;
            case "usage" -> 0;
            case "isClosed" -> false;
            default -> null;
         }
      );
      GpuBuffer ib2 = (GpuBuffer)Proxy.newProxyInstance(
         GpuBuffer.class.getClassLoader(),
         new Class<?>[]{GpuBuffer.class},
         (proxy, method, args) -> switch (method.getName()) {
            case "size" -> 128L;
            case "usage" -> 0;
            case "isClosed" -> false;
            default -> null;
         }
      );
      RenderTypePrepareAccess access = (RenderTypePrepareAccess)Proxy.newProxyInstance(
         RenderTypePrepareAccess.class.getClassLoader(),
         new Class<?>[]{RenderTypePrepareAccess.class},
         (proxy, method, args) -> {
            if (method.getName().equals("aeterna$bindTextures")) {
               bindTexCalls.incrementAndGet();
               return true;
            }
            return null;
         }
      );
      Object rt1 = new Object();
      GpuBufferSlice slice1 = new GpuBufferSlice(ib1, 0L, 64L);
      GpuBufferSlice slice2 = new GpuBufferSlice(ib1, 64L, 64L);

      GpuPassState state = new GpuPassState();
      state.bindPipeline(pass, p1);
      state.bindTextures(pass, rt1, access);
      state.bindDynamicTransforms(pass, slice1);
      state.bindIndexBuffer(pass, ib1, IndexType.SHORT);

      state.bindPipeline(pass, p1);
      state.bindTextures(pass, rt1, access);
      state.bindDynamicTransforms(pass, slice1);
      state.bindIndexBuffer(pass, ib1, IndexType.SHORT);
      assertEquals(1, setPipelineCalls.get());
      assertEquals(1, bindTexCalls.get());
      assertEquals(1, setUniformCalls.get());
      assertEquals(1, setIndexCalls.get());

      // pipeline switch forces texture rebind even w/ same renderTypeKey
      state.bindPipeline(pass, p2);
      state.bindTextures(pass, rt1, access);
      state.bindDynamicTransforms(pass, slice2);
      state.bindIndexBuffer(pass, ib1, IndexType.INT);
      state.bindIndexBuffer(pass, ib2, IndexType.INT);
      assertEquals(2, setPipelineCalls.get());
      assertEquals(2, bindTexCalls.get());
      assertEquals(2, setUniformCalls.get());
      assertEquals(3, setIndexCalls.get());

      state.reset();
      state.bindPipeline(pass, p2);
      state.bindTextures(pass, rt1, access);
      state.bindDynamicTransforms(pass, slice2);
      state.bindIndexBuffer(pass, ib2, IndexType.INT);
      assertEquals(3, setPipelineCalls.get());
      assertEquals(3, bindTexCalls.get());
      assertEquals(3, setUniformCalls.get());
      assertEquals(4, setIndexCalls.get());
   }

   @Test
   void vertexReplayPreCachedSameVerticesAndNativeMemCopy() {
      VertexFormat format = DefaultVertexFormat.ENTITY;
      int stride = format.getVertexSize();
      int posOffset = VertexReplay.positionOffset(format);
      // full non-position byte range -> exercises cached range compare
      int[] ranges = posOffset == 0 ? new int[]{12, stride} : new int[]{0, posOffset, posOffset + 12, stride};
      byte[] a = new byte[stride];
      byte[] b = new byte[stride];
      for (int i = 0; i < stride; i++) {
         a[i] = (byte)(i + 1);
         b[i] = (byte)(i + 1);
      }
      ByteBuffer ba = ByteBuffer.wrap(a).order(ByteOrder.nativeOrder());
      ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.nativeOrder());
      ba.putFloat(posOffset, 1.0F);
      ba.putFloat(posOffset + 4, 2.0F);
      ba.putFloat(posOffset + 8, 3.0F);
      bb.putFloat(posOffset, 3.0F);
      bb.putFloat(posOffset + 4, 1.5F);
      bb.putFloat(posOffset + 8, -1.0F);

      assertTrue(VertexReplay.sameVertices(a, a, stride, posOffset, ranges, 1, 0.0F, 0.0F, 0.0F));
      assertTrue(VertexReplay.sameVertices(a, b, stride, posOffset, ranges, 1, 2.0F, -0.5F, -4.0F));
      assertFalse(VertexReplay.sameVertices(a, b, stride, posOffset, ranges, 1, 2.1F, -0.5F, -4.0F));
      b[posOffset + 12] ^= 1;
      assertFalse(VertexReplay.sameVertices(a, b, stride, posOffset, ranges, 1, 2.0F, -0.5F, -4.0F));

      long ptr = MemoryUtil.nmemAlloc(stride);
      try {
         byte[] roundTrip = new byte[stride + 8];
         MemoryUtil.memCopy(a, ptr, 0, stride);
         MemoryUtil.memCopy(ptr, roundTrip, 4, stride);
         for (int i = 0; i < stride; i++) {
            assertEquals(a[i], roundTrip[i + 4]);
         }
      } finally {
         MemoryUtil.nmemFree(ptr);
      }
   }

   @Test
   void bodyLosCacheExtendsWhenStationaryAndInvalidatesOnMoveTeleportOrBlockChange() {
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(-1L, 10L, 1, 1, 0, 0, 0, 5, 5, 5, 0, 0, 0, 5, 5, 5));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(10L, 9L, 1, 1, 0, 0, 0, 5, 5, 5, 0, 0, 0, 5, 5, 5));

      // age 0..1: small motion valid, teleport (>=2.0) invalid
      assertTrue(SpatialVisibilityCache.isBodyLosStillValid(10L, 11L, 1, 1, 0, 0, 0, 5, 5, 5, 1.0, 0, 0, 5.5, 5, 5));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(10L, 11L, 1, 1, 0, 0, 0, 5, 5, 5, 0, 0, 0, 7.1, 5, 5));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(10L, 11L, 1, 1, 0, 0, 0, 5, 5, 5, 2.1, 0, 0, 5, 5, 5));

      // age 2..7 stationary window: <0.25 valid, >=0.25 invalid
      assertTrue(SpatialVisibilityCache.isBodyLosStillValid(10L, 17L, 1, 1, 0, 0, 0, 5, 5, 5, 0.2, 0.1, -0.2, 5.2, 4.9, 5.1));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(10L, 17L, 1, 1, 0, 0, 0, 5, 5, 5, 0.26, 0, 0, 5, 5, 5));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(10L, 17L, 1, 1, 0, 0, 0, 5, 5, 5, 0, 0, 0, 5.26, 5, 5));

      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(10L, 18L, 1, 1, 0, 0, 0, 5, 5, 5, 0, 0, 0, 5, 5, 5));

      // block geometry epoch change invalidates even at age 0
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(10L, 10L, 1, 2, 0, 0, 0, 5, 5, 5, 0, 0, 0, 5, 5, 5));
   }

   @Test
   void guiTextCacheDetectsObfuscatedCodesAndSniffsSinglePass() {
      assertTrue(GuiTextCache.containsObfuscatedCode("\u00a7ksecret"));
      assertTrue(GuiTextCache.containsObfuscatedCode("prefix \u00a7Ksecret"));
      assertTrue(GuiTextCache.containsObfuscatedCode("\u00a7\u00a7ksecret"));
      assertFalse(GuiTextCache.containsObfuscatedCode("\u00a7aHello \u00a7lWorld"));
      assertFalse(GuiTextCache.containsObfuscatedCode("trailing\u00a7"));
      assertFalse(GuiTextCache.containsObfuscatedCode(""));

      AtomicInteger walkCount = new AtomicInteger();
      FormattedCharSequence normal = sink -> {
         walkCount.incrementAndGet();
         return sink.accept(0, Style.EMPTY, 'A');
      };
      assertFalse(GuiTextCache.sniffAndAccept(normal, (idx, style, cp) -> true));
      assertEquals(1, walkCount.get());

      AtomicInteger obfWalkCount = new AtomicInteger();
      Style obfStyle = Style.EMPTY.withObfuscated(true);
      FormattedCharSequence obfuscated = sink -> {
         obfWalkCount.incrementAndGet();
         return sink.accept(0, Style.EMPTY, 'A') && sink.accept(1, obfStyle, 'B');
      };
      assertTrue(GuiTextCache.sniffAndAccept(obfuscated, (idx, style, cp) -> true));
      assertEquals(1, obfWalkCount.get());
   }

   @Test
   void guiItemCacheInstanceSlotTracksTwoContextsWithoutEvicting() {
      InstanceEntry entry = new InstanceEntry(null, DataComponentMap.EMPTY, 0, null);
      TrackingItemStackRenderState hotbarState = new TrackingItemStackRenderState();
      TrackingItemStackRenderState hudState = new TrackingItemStackRenderState();

      entry.store(1, true, hotbarState);
      entry.store(0, false, hudState);

      assertTrue(entry.find(1, true) == hotbarState);
      assertTrue(entry.find(0, false) == hudState);
      assertTrue(entry.find(2, true) == null);

      TrackingItemStackRenderState thirdState = new TrackingItemStackRenderState();
      entry.store(2, true, thirdState);
      assertTrue(entry.find(2, true) == thirdState);
      assertTrue(entry.find(0, false) == hudState);
   }

   @Test
   void renderStateCacheEpochAdvancesOnInvalidateAll() {
      int before = io.github.aeterna.RenderStateCache.currentEpoch();
      io.github.aeterna.RenderStateCache.invalidateAll();
      assertEquals(before + 1, io.github.aeterna.RenderStateCache.currentEpoch());
   }

   @Test
   void bodyLosStaggerSpreadsMovingExpiryAcrossOddAndEvenTicks() {
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(100L, 102L, 1, 1, 0, 64, 0, 10, 64, 10, 0.5, 64, 0.5, 10, 64, 10, 0));
      assertTrue(SpatialVisibilityCache.isBodyLosStillValid(100L, 102L, 1, 1, 0, 64, 0, 10, 64, 10, 0.5, 64, 0.5, 10, 64, 10, 1));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(100L, 103L, 1, 1, 0, 64, 0, 10, 64, 10, 0.5, 64, 0.5, 10, 64, 10, 1));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(100L, 102L, 1, 1, 0, 64, 0, 10, 64, 10, 2.5, 64, 0.0, 10, 64, 10, 1));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(100L, 102L, 1, 2, 0, 64, 0, 10, 64, 10, 0.5, 64, 0.5, 10, 64, 10, 1));
   }

   @Test
   void guiItemCacheVisualPatchIgnoresNonVisualComponentsAndRespectsOrder() {
      net.minecraft.core.component.DataComponentType<String> visualA = new net.minecraft.core.component.DataComponentType<>() {
         @Override public com.mojang.serialization.Codec<String> codec() { return null; }
         @Override public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, String> streamCodec() { return null; }
         @Override public boolean ignoreSwapAnimation() { return false; }
      };
      net.minecraft.core.component.DataComponentType<String> visualB = new net.minecraft.core.component.DataComponentType<>() {
         @Override public com.mojang.serialization.Codec<String> codec() { return null; }
         @Override public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, String> streamCodec() { return null; }
         @Override public boolean ignoreSwapAnimation() { return false; }
      };
      net.minecraft.core.component.DataComponentType<String> loreLike = new net.minecraft.core.component.DataComponentType<>() {
         @Override public com.mojang.serialization.Codec<String> codec() { return null; }
         @Override public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, String> streamCodec() { return null; }
         @Override public boolean ignoreSwapAnimation() { return false; }
      };

      it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap<net.minecraft.core.component.DataComponentType<?>, Object> map1 =
         new it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap<>();
      map1.put(visualA, java.util.Optional.of("glint"));
      map1.put(loreLike, java.util.Optional.of("HP: 100"));
      map1.put(visualB, java.util.Optional.of("dyed"));

      it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap<net.minecraft.core.component.DataComponentType<?>, Object> map2 =
         new it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap<>();
      map2.put(visualB, java.util.Optional.of("dyed"));
      map2.put(loreLike, java.util.Optional.of("HP: 50"));
      map2.put(visualA, java.util.Optional.of("glint"));

      Object itemId = new Object();
      java.util.function.Predicate<net.minecraft.core.component.DataComponentType<?>> ignore = t -> t == loreLike;
      assertEquals(
         io.github.aeterna.gui.GuiItemCache.visualPatchHash(itemId, map1, ignore),
         io.github.aeterna.gui.GuiItemCache.visualPatchHash(itemId, map2, ignore)
      );
      assertTrue(io.github.aeterna.gui.GuiItemCache.sameVisualPatch(map1, map2, ignore));

      it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap<net.minecraft.core.component.DataComponentType<?>, Object> mapDiff =
         new it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap<>(map2);
      mapDiff.put(visualB, java.util.Optional.empty());
      assertFalse(io.github.aeterna.gui.GuiItemCache.sameVisualPatch(map1, mapDiff, ignore));

      it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap<net.minecraft.core.component.DataComponentType<?>, Object> mapMissing =
         new it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap<>();
      mapMissing.put(visualA, java.util.Optional.of("glint"));
      assertFalse(io.github.aeterna.gui.GuiItemCache.sameVisualPatch(map1, mapMissing, ignore));
   }

   @Test
   void hiddenBodyLosTightensCornerRevealCadence() {
      // occluded dynamic <24 blocks: expires age 1 or disp >=0.5
      assertTrue(SpatialVisibilityCache.isBodyLosStillValid(100L, 100L, 1, 1, 0, 64, 0, 10, 64, 10, 0.2, 64, 0.2, 10, 64, 10, 1, false));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(100L, 101L, 1, 1, 0, 64, 0, 10, 64, 10, 0.3, 64, 0.3, 10, 64, 10, 1, false));
      assertFalse(SpatialVisibilityCache.isBodyLosStillValid(100L, 100L, 1, 1, 0, 64, 0, 10, 64, 10, 0.6, 64, 0.0, 10, 64, 10, 1, false));
      // occluded dynamic >=24 blocks: staggered 2-3t, 1.5-block cadence
      assertTrue(SpatialVisibilityCache.isBodyLosStillValid(100L, 101L, 1, 1, 0, 64, 0, 40, 64, 0, 0.6, 64, 0.0, 40, 64, 0, 0, false));
      // visible dynamic: staggered 2-3t, 2.0-block cadence
      assertTrue(SpatialVisibilityCache.isBodyLosStillValid(100L, 101L, 1, 1, 0, 64, 0, 10, 64, 10, 0.6, 64, 0.0, 10, 64, 10, 0, true));
      assertTrue(SpatialVisibilityCache.isBodyLosStillValid(100L, 102L, 1, 1, 0, 64, 0, 10, 64, 10, 0.6, 64, 0.0, 10, 64, 10, 1, true));
   }

   @Test
   void mouseModeStateDeduplicatesRedundantRelativeModeChanges() {
      io.github.aeterna.latency.MouseModeState.reset();
      assertFalse(io.github.aeterna.latency.MouseModeState.shouldSkipSdlCall(42L, false));
      io.github.aeterna.latency.MouseModeState.recordSdlMode(42L, false);
      assertTrue(io.github.aeterna.latency.MouseModeState.shouldSkipSdlCall(42L, false));
      assertFalse(io.github.aeterna.latency.MouseModeState.shouldSkipSdlCall(42L, true));
      assertFalse(io.github.aeterna.latency.MouseModeState.shouldSkipSdlCall(99L, false));
      io.github.aeterna.latency.MouseModeState.reset();
      assertFalse(io.github.aeterna.latency.MouseModeState.shouldSkipSdlCall(42L, false));
   }

   @Test
   void virtualGuiCursorClampsWithinScreenBounds() {
      assertEquals(0.0, io.github.aeterna.latency.VirtualGuiCursor.clampCoord(-12.5, 1919.0));
      assertEquals(1919.0, io.github.aeterna.latency.VirtualGuiCursor.clampCoord(2400.0, 1919.0));
      assertEquals(540.5, io.github.aeterna.latency.VirtualGuiCursor.clampCoord(540.5, 1079.0));
      assertEquals(0.0, io.github.aeterna.latency.VirtualGuiCursor.clampCoord(10.0, 0.0));
   }

   @Test
   void raycastBudgetDefersRoutineChecksOnTickFramesOnly() {
      assertTrue(SpatialVisibilityCache.canDeferRoutineRaycast(true, 16, 1L, true, false));
      assertTrue(SpatialVisibilityCache.canDeferRoutineRaycast(false, 0, 1L, true, false));
      assertFalse(SpatialVisibilityCache.canDeferRoutineRaycast(false, 8, 1L, true, false));
      assertFalse(SpatialVisibilityCache.canDeferRoutineRaycast(true, 0, 1L, false, false));
      assertFalse(SpatialVisibilityCache.canDeferRoutineRaycast(true, 0, 1L, true, true));
      assertFalse(SpatialVisibilityCache.canDeferRoutineRaycast(true, 0, 4L, true, false));
   }

   @Test
   void stationaryArmorStandTickSkipGuardsMovementAndEffects() {
      assertTrue(SpatialVisibilityCache.canSkipClientArmorStandTick(true, true, 3, false, false, 0.0, true, true));
      assertFalse(SpatialVisibilityCache.canSkipClientArmorStandTick(false, true, 3, false, false, 0.0, true, true));
      assertFalse(SpatialVisibilityCache.canSkipClientArmorStandTick(true, false, 3, false, false, 0.0, true, true));
      assertFalse(SpatialVisibilityCache.canSkipClientArmorStandTick(true, true, 2, false, false, 0.0, true, true));
      assertFalse(SpatialVisibilityCache.canSkipClientArmorStandTick(true, true, 3, true, false, 0.0, true, true));
      assertFalse(SpatialVisibilityCache.canSkipClientArmorStandTick(true, true, 3, false, true, 0.0, true, true));
      assertFalse(SpatialVisibilityCache.canSkipClientArmorStandTick(true, true, 3, false, false, 0.01, true, true));
      assertFalse(SpatialVisibilityCache.canSkipClientArmorStandTick(true, true, 3, false, false, 0.0, false, true));
      assertFalse(SpatialVisibilityCache.canSkipClientArmorStandTick(true, true, 3, false, false, 0.0, true, false));
   }

   @Test
   void storageScopedPassOwnershipIsolatesNestedOffscreenFrames() {
      Object levelStorage = new Object();
      Object handStorage = new Object();
      Object offscreenStorage = new Object();
      try {
         GpuRegionBatchManager.setActiveLevelStorage(levelStorage);
         assertTrue(GpuRegionBatchManager.isActiveLevelStorage(levelStorage));
         assertFalse(GpuRegionBatchManager.isActiveLevelStorage(offscreenStorage));
         assertFalse(GpuRegionBatchManager.isActiveLevelStorage(null));
         assertFalse(GpuRegionBatchManager.isLevelPassActive());

         assertFalse(GpuRegionBatchManager.setPreparingLevelFrame(true));
         assertTrue(GpuRegionBatchManager.isLevelPassActive());

         // nested off-screen PiP prepare (e.g. ImmediatelyFast sign atlas)
         boolean prevLevel = GpuRegionBatchManager.setPreparingLevelFrame(false);
         assertTrue(prevLevel);
         assertFalse(GpuRegionBatchManager.isLevelPassActive());
         GpuRegionBatchManager.setPreparingLevelFrame(prevLevel);
         assertTrue(GpuRegionBatchManager.isLevelPassActive());

         GpuRegionBatchManager.setActiveLevelStorage(null);
         assertFalse(GpuRegionBatchManager.isActiveLevelStorage(levelStorage));
         assertFalse(GpuRegionBatchManager.isLevelPassActive());

         ItemGpuBatchManager.beginHandPass(handStorage);
         assertTrue(ItemGpuBatchManager.isActiveHandStorage(handStorage));
         assertFalse(ItemGpuBatchManager.isActiveHandStorage(offscreenStorage));
         assertFalse(ItemGpuBatchManager.isActiveHandStorage(null));
         assertFalse(ItemGpuBatchManager.isHandPassActive());

         assertFalse(ItemGpuBatchManager.setPreparingHandFrame(true));
         assertTrue(ItemGpuBatchManager.isHandPassActive());

         boolean prevHand = ItemGpuBatchManager.setPreparingHandFrame(false);
         assertTrue(prevHand);
         assertFalse(ItemGpuBatchManager.isHandPassActive());
         ItemGpuBatchManager.setPreparingHandFrame(prevHand);
         assertTrue(ItemGpuBatchManager.isHandPassActive());

         ItemGpuBatchManager.endHandPass();
         assertFalse(ItemGpuBatchManager.isActiveHandStorage(handStorage));
         assertFalse(ItemGpuBatchManager.isHandPassActive());
      } finally {
         GpuRegionBatchManager.setActiveLevelStorage(null);
         ItemGpuBatchManager.endHandPass();
      }
   }

   @Test
   void itemGpuBatchManagerRejectsSmallOrTranslucentDynamicMeshes() {
      assertFalse(ItemGpuBatchManager.shouldRetainDynamicMesh(GpuPassPhase.SOLID, 24));
      assertFalse(ItemGpuBatchManager.shouldRetainDynamicMesh(GpuPassPhase.TRANSLUCENT, 512));
      assertFalse(ItemGpuBatchManager.shouldRetainDynamicMesh(GpuPassPhase.OIT, 512));
      assertFalse(ItemGpuBatchManager.shouldRetainDynamicMesh(null, 512));
      assertTrue(ItemGpuBatchManager.shouldRetainDynamicMesh(GpuPassPhase.SOLID, ItemGpuBatchManager.MIN_DYNAMIC_GPU_VERTICES));
      assertTrue(ItemGpuBatchManager.shouldRetainDynamicMesh(GpuPassPhase.SOLID, 24, true));
      assertFalse(ItemGpuBatchManager.shouldRetainDynamicMesh(GpuPassPhase.TRANSLUCENT, 24, true));
   }

   @Test
   void gpuPassStateDeduplicatesVertexBufferSlices() {
      AtomicInteger setVertexCalls = new AtomicInteger();
      RenderPass pass = (RenderPass)Proxy.newProxyInstance(
         RenderPass.class.getClassLoader(),
         new Class<?>[]{RenderPass.class},
         (proxy, method, args) -> {
            if ("setVertexBuffer".equals(method.getName())) {
               setVertexCalls.incrementAndGet();
            }
            return null;
         }
      );
      GpuBuffer vb = (GpuBuffer)Proxy.newProxyInstance(
         GpuBuffer.class.getClassLoader(),
         new Class<?>[]{GpuBuffer.class},
         (proxy, method, args) -> switch (method.getName()) {
            case "size" -> 256L;
            case "usage" -> 0;
            case "isClosed" -> false;
            default -> null;
         }
      );
      GpuBufferSlice slice1 = new GpuBufferSlice(vb, 0L, 128L);
      GpuBufferSlice slice2 = new GpuBufferSlice(vb, 128L, 128L);

      GpuPassState state = new GpuPassState();
      state.bindVertexBuffer(pass, slice1);
      state.bindVertexBuffer(pass, slice1);
      assertEquals(1, setVertexCalls.get());

      state.bindVertexBuffer(pass, slice2);
      assertEquals(2, setVertexCalls.get());

      state.reset();
      state.bindVertexBuffer(pass, slice2);
      assertEquals(3, setVertexCalls.get());
   }

   @Test
   void gpuRegionBatchManagerActiveCellsStayInSyncWithMap() {
      GpuRegionBatchManager.clearAll();
      try {
         assertTrue(GpuRegionBatchManager.activeCells().isEmpty());
         long key1 = SectionPos.asLong(1, 4, 2);
         long key2 = SectionPos.asLong(2, 4, 2);
         GpuRegionBatchManager.getOrCreateCell(key1);
         GpuRegionBatchManager.getOrCreateCell(key1);
         GpuRegionBatchManager.getOrCreateCell(key2);
         assertEquals(2, GpuRegionBatchManager.activeCells().size());
         assertEquals(2, GpuRegionBatchManager.activeCellCount());
      } finally {
         GpuRegionBatchManager.clearAll();
      }
      assertTrue(GpuRegionBatchManager.activeCells().isEmpty());
   }

   @Test
   void perSkullObeRetentionAllowsOnlyUnbakedSkulls() {
      assertTrue(ModCompat.shouldRetainSkullBlock(true, false, true, false));
      assertFalse(ModCompat.shouldRetainSkullBlock(true, false, true, true));
      assertTrue(ModCompat.shouldRetainSkullBlock(true, false, false, false));
      assertFalse(ModCompat.shouldRetainSkullBlock(true, true, false, false));
      assertFalse(ModCompat.shouldRetainSkullBlock(false, false, true, false));
   }

   @Test
   void continuouslyAnimatedMobsAreLiveExceptGuardian() {
      assertTrue(RenderStateCache.isContinuouslyAnimatedLive(true, true, false, false));
      assertFalse(RenderStateCache.isContinuouslyAnimatedLive(false, true, false, false));
      assertFalse(RenderStateCache.isContinuouslyAnimatedLive(true, true, false, true));
      assertFalse(RenderStateCache.isContinuouslyAnimatedLive(true, false, false, false));
      assertFalse(RenderStateCache.isContinuouslyAnimatedLive(true, true, true, false));
   }

   @Test
   void ambientParticleNeighborhoodIsolatesSingleAmbientChunk() {
      boolean[] grid = new boolean[49];
      // ambient chunk (-2,-2) -> index (1,1) in 7x7 grid
      grid[1 * 7 + 1] = true;
      assertTrue(SpatialVisibilityCache.hasAmbientInNeighborhood(grid, -2, -2));
      assertTrue(SpatialVisibilityCache.hasAmbientInNeighborhood(grid, -1, -1));
      assertFalse(SpatialVisibilityCache.hasAmbientInNeighborhood(grid, 0, 0));
      assertFalse(SpatialVisibilityCache.hasAmbientInNeighborhood(grid, 2, 2));
   }

   @Test
   void scoreboardLinesVersionAndSettingsMaskTrackChanges() {
      boolean prevHideLines = ScoreboardLines.hideLines;
      boolean prevLoc = ScoreboardLines.hideCatacombsLocation;
      boolean prevTime = ScoreboardLines.hideTimeElapsed;
      boolean prevCleared = ScoreboardLines.hideCleared;
      try {
         int v0 = ScoreboardLines.version;
         ScoreboardLines.markDirty();
         assertEquals(v0 + 1, ScoreboardLines.version);

         ScoreboardLines.hideLines = false;
         ScoreboardLines.hideCatacombsLocation = false;
         ScoreboardLines.hideTimeElapsed = false;
         ScoreboardLines.hideCleared = false;
         assertEquals(0, ScoreboardLines.settingsMask());

         ScoreboardLines.hideLines = true;
         ScoreboardLines.hideCleared = true;
         assertEquals(9, ScoreboardLines.settingsMask());
      } finally {
         ScoreboardLines.hideLines = prevHideLines;
         ScoreboardLines.hideCatacombsLocation = prevLoc;
         ScoreboardLines.hideTimeElapsed = prevTime;
         ScoreboardLines.hideCleared = prevCleared;
      }
   }

   @Test
   void retainedHudCaptureRoutingSkipsForeignLayers() {
      assertEquals(4, RetainedHudCache.LAYER_COUNT);
      assertTrue(RetainedHudCache.RING_BUFFER_SLOTS >= 10);
      assertFalse(RetainedHudCache.shouldSkipDuringCapture(RetainedHudCache.LAYER_NONE, RetainedHudCache.LAYER_HOTBAR_BARS));
      assertFalse(RetainedHudCache.shouldSkipDuringCapture(RetainedHudCache.LAYER_HOTBAR_BARS, RetainedHudCache.LAYER_HOTBAR_BARS));
      assertTrue(RetainedHudCache.shouldSkipDuringCapture(RetainedHudCache.LAYER_HOTBAR_BARS, RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS));
      assertTrue(RetainedHudCache.shouldSkipDuringCapture(RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS, RetainedHudCache.LAYER_ENGINEER_HUDS));
      assertTrue(RetainedHudCache.shouldSkipDuringCapture(RetainedHudCache.LAYER_ENGINEER_HUDS, RetainedHudCache.LAYER_STATIC_PACKETS));
      assertTrue(RetainedHudCache.shouldSkipDuringCapture(RetainedHudCache.LAYER_STATIC_PACKETS, RetainedHudCache.LAYER_NONE));
   }

   @Test
   void retainedHudThirdPartyLayerCapsStrictlyAt20Hz() {
      assertTrue(RetainedHudCache.shouldRebuildThirdPartyModHuds(false, 10, 10, false));
      assertFalse(RetainedHudCache.shouldRebuildThirdPartyModHuds(true, 10, 10, false));
      assertTrue(RetainedHudCache.shouldRebuildThirdPartyModHuds(true, 11, 10, false));
      assertTrue(RetainedHudCache.shouldRebuildThirdPartyModHuds(true, 10, 10, true));
   }

   @Test
   void retainedHudHeartAnimationTracksRegenDamageAndHiding() {
      assertFalse(RetainedHudCache.shouldAnimateHearts(false, false, 20.0F, 0.0F, 20, 0L, 100));
      assertTrue(RetainedHudCache.shouldAnimateHearts(false, true, 20.0F, 0.0F, 20, 0L, 100));
      assertTrue(RetainedHudCache.shouldAnimateHearts(false, false, 4.0F, 0.0F, 4, 0L, 100));
      assertTrue(RetainedHudCache.shouldAnimateHearts(false, false, 16.0F, 0.0F, 20, 0L, 100));
      assertTrue(RetainedHudCache.shouldAnimateHearts(false, false, 18.0F, 0.0F, 18, 105L, 100));
      assertFalse(RetainedHudCache.shouldAnimateHearts(true, true, 2.0F, 0.0F, 20, 105L, 100));
   }

   @Test
   void hologramSliceOrderingGroupsPipelineTextureSlabThenDrawOrder() {
      // sort keys: pipeline, renderType, slab, then back-to-front drawOrder
      assertTrue(HologramGpuBatchManager.compareSliceOrder(1, 50, 50, 99, 2, 1, 1, 0) < 0);
      assertTrue(HologramGpuBatchManager.compareSliceOrder(1, 2, 50, 99, 1, 5, 1, 0) < 0);
      assertTrue(HologramGpuBatchManager.compareSliceOrder(1, 2, 3, 99, 1, 2, 7, 0) < 0);
      assertTrue(HologramGpuBatchManager.compareSliceOrder(1, 2, 3, 4, 1, 2, 3, 9) < 0);
      assertEquals(0, HologramGpuBatchManager.compareSliceOrder(1, 2, 3, 4, 1, 2, 3, 4));
   }

   @Test
   void hudRetainedCacheMixinWrapsOutsideFabricApiHudMixin() throws Exception {
      try (var in = RetainedHudCache.class.getClassLoader().getResourceAsStream("io/github/aeterna/mixin/HudRetainedCacheMixin.class")) {
         assertNotNull(in);
         var reader = new org.objectweb.asm.ClassReader(in);
         var node = new org.objectweb.asm.tree.ClassNode();
         reader.accept(node, org.objectweb.asm.ClassReader.SKIP_CODE | org.objectweb.asm.ClassReader.SKIP_DEBUG);
         Integer priority = null;
         if (node.invisibleAnnotations != null) {
            for (var ann : node.invisibleAnnotations) {
               if ("Lorg/spongepowered/asm/mixin/Mixin;".equals(ann.desc) && ann.values != null) {
                  for (int i = 0; i + 1 < ann.values.size(); i += 2) {
                     if ("priority".equals(ann.values.get(i))) {
                        priority = (Integer)ann.values.get(i + 1);
                     }
                  }
               }
            }
         }
         assertNotNull(priority, "HudRetainedCacheMixin must explicitly set priority > 1000");
         assertTrue(priority > 1000, "HudRetainedCacheMixin priority must be > 1000 to wrap outside Fabric API HudMixin");
      }
   }

   @Test
   void virtualGuiCursorDeferredReleaseWaitsOneFrameAndCancelsOnGrab() {
      VirtualGuiCursor.cancelDeferredRelease();
      VirtualGuiCursor.exitToGrab();
      assertFalse(VirtualGuiCursor.isDeferredOsRelease());

      assertFalse(VirtualGuiCursor.stepDeferredRelease(true, true, false));

      VirtualGuiCursor.cancelDeferredRelease();
      assertFalse(VirtualGuiCursor.isDeferredOsRelease());
   }

   @Test
   void newPerfMixinsExistOnClasspath() {
      ClassLoader cl = RetainedHudCache.class.getClassLoader();
      assertNotNull(cl.getResource("io/github/aeterna/mixin/GuiRenderStateFlagMixin.class"));
      assertNotNull(cl.getResource("io/github/aeterna/mixin/PreparedTextBoundsMixin.class"));
      assertNotNull(cl.getResource("io/github/aeterna/mixin/StringSplitterWidthMixin.class"));
      assertNotNull(cl.getResource("io/github/aeterna/mixin/DynamicGpuDataUboMixin.class"));
   }

   @Test
   void safeCharSequenceCachesWidthSlotAndItemMinVerticesLowered() {
      GuiTextCache.SafeCharSequence safe = new GuiTextCache.SafeCharSequence(FormattedCharSequence.EMPTY);
      safe.cachedWidth = 42.0F;
      assertEquals(42.0F, safe.cachedWidth);
      assertTrue(ItemGpuBatchManager.MIN_DYNAMIC_GPU_VERTICES <= 96);
   }

   @Test
   void engineerHudCacheAdaptivePassSplitsStaticByDefault() {
      assertTrue(com.engineerclient.hud.EngineerHudCache.shouldRenderHudInPass(0, true));
      assertFalse(com.engineerclient.hud.EngineerHudCache.shouldRenderHudInPass(0, false));
      assertTrue(com.engineerclient.hud.EngineerHudCache.shouldRenderHudInTier(0, com.engineerclient.hud.EngineerHudCache.TIER_STATIC));
      assertFalse(com.engineerclient.hud.EngineerHudCache.shouldRenderHudInTier(0, com.engineerclient.hud.EngineerHudCache.TIER_SLOW));
      assertFalse(com.engineerclient.hud.EngineerHudCache.shouldRenderHudInTier(0, com.engineerclient.hud.EngineerHudCache.TIER_FAST));
      assertFalse(com.engineerclient.hud.EngineerHudCache.isHudDynamic(0));
      assertEquals(16, RetainedHudCache.RING_BUFFER_SLOTS);
   }

   @Test
   void frameWatchFormatsHudRebuildMasksAndDetectsPresentThreadWait() throws Exception {
      assertNotNull(
         com.adm.clickgui.HudLayer.class.getDeclaredMethod(
            "render",
            net.minecraft.client.gui.GuiGraphicsExtractor.class,
            boolean.class,
            int.class,
            int.class
         )
      );
      assertEquals("none", io.github.aeterna.FrameWatch.formatHudMask(0));
      assertEquals(
         "HOTBAR|ENG_STATIC|ENG_SLOW|STATIC",
         io.github.aeterna.FrameWatch.formatHudMask(
            io.github.aeterna.FrameWatch.HUD_MASK_HOTBAR
               | io.github.aeterna.FrameWatch.HUD_MASK_ENG_STATIC
               | io.github.aeterna.FrameWatch.HUD_MASK_ENG_SLOW
               | io.github.aeterna.FrameWatch.HUD_MASK_STATIC
         )
      );
      StackTraceElement[] waiting = new StackTraceElement[]{
         new StackTraceElement("jdk.internal.misc.Unsafe", "park", "Unsafe.java", 0),
         new StackTraceElement("org.polyfrost.polydium.client.perf.PresentThread", "drain", "PresentThread.java", 1)
      };
      assertTrue(io.github.aeterna.FrameWatch.shouldCapturePresentThread(waiting));
      StackTraceElement[] normal = new StackTraceElement[]{
         new StackTraceElement("net.minecraft.client.Minecraft", "renderFrame", "Minecraft.java", 1)
      };
      assertFalse(io.github.aeterna.FrameWatch.shouldCapturePresentThread(normal));
   }

   private record StubResident(
      long sectionKey,
      double minX,
      double minY,
      double minZ,
      double maxX,
      double maxY,
      double maxZ,
      boolean hasNameTag,
      boolean isGlowing
   ) implements ResidentEntry {
      @Override
      public boolean isCulledByMods() {
         return false;
      }

      @Override
      public boolean isReadyForGpu() {
         return false;
      }

      @Override
      public List<RegionDrawSlice> gpuSlices() {
         return List.of();
      }

      @Override
      public void attachCell(RegionCell cell) {
      }
   }
}
