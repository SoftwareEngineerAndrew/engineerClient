package io.github.aeterna.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// Retained world overlays: GPU memory bookkeeping across world swaps and the "drawn after its level was swapped" tripwire, through
// a recording backend (no device headless).
final class OverlayGpuBatchManagerTest {
   private static final class FakeBackend implements OverlayGpuBatchManager.Backend {
      final Set<Object> live = new HashSet<>();
      int allocations;
      int releases;
      long bytesWritten;
      boolean renderThread = true;

      @Override
      public Object allocate(String pool, int bytes) {
         Object h = new Object();
         this.live.add(h);
         this.allocations++;
         return h;
      }

      @Override
      public void write(Object handle, ByteBuffer data, int bytes) {
         assertTrue(this.live.contains(handle), "write to a released allocation");
         this.bytesWritten += bytes;
      }

      @Override
      public GpuBufferSlice slice(Object handle, int offset, int length) {
         return null;
      }

      @Override
      public void release(Object handle) {
         assertTrue(this.live.remove(handle), "double release");
         this.releases++;
      }

      @Override
      public boolean isClosed(Object handle) {
         return !this.live.contains(handle);
      }

      @Override
      public boolean onRenderThread() {
         return this.renderThread;
      }
   }

   private OverlayGpuBatchManager.Backend saved;
   private FakeBackend fake;

   @BeforeEach
   void setUp() {
      this.saved = OverlayGpuBatchManager.backend;
      this.fake = new FakeBackend();
      OverlayGpuBatchManager.backend = this.fake;
      OverlayGpuBatchManager.clearAll();
      OverlayGpuBatchManager.enabled = true;
      OverlayGpuBatchManager.autoOff = false;
   }

   @AfterEach
   void tearDown() {
      OverlayGpuBatchManager.clearAll();
      OverlayGpuBatchManager.backend = this.saved;
   }

   private static int upload(OverlayGpuBatchManager.Layer layer, int bytes) {
      ByteBuffer data = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
      int[] offsets = new int[OverlayGpuBatchManager.VARIANTS];
      int[] counts = new int[OverlayGpuBatchManager.VARIANTS];
      counts[7] = 4;
      byte[] order = {7};
      return OverlayGpuBatchManager.upload(layer, data, bytes, offsets, counts, order, 1, new int[0], new int[0], new int[0], 0, 0, 64, 0, false);
   }

   @Test
   void worldSwapFreesEveryLayerAndItsMemory() {
      OverlayGpuBatchManager.syncWorld(new Object());
      OverlayGpuBatchManager.Layer[] layers = new OverlayGpuBatchManager.Layer[5];
      int total = 0;
      for (int i = 0; i < layers.length; i++) {
         layers[i] = OverlayGpuBatchManager.createLayer(i, "test" + i);
         assertEquals(OverlayGpuBatchManager.R_NONE, upload(layers[i], 96 * (i + 1)));
         total += 96 * (i + 1);
      }
      assertEquals(5, OverlayGpuBatchManager.liveLayerCount());
      assertEquals(total, OverlayGpuBatchManager.retainedBytes);
      assertEquals(5, this.fake.live.size());
      int epoch = OverlayGpuBatchManager.epoch();
      for (OverlayGpuBatchManager.Layer layer : layers) {
         assertTrue(OverlayGpuBatchManager.isLive(layer));
      }

      long swaps = OverlayGpuBatchManager.worldSwaps;
      OverlayGpuBatchManager.syncWorld(new Object());

      assertEquals(swaps + 1, OverlayGpuBatchManager.worldSwaps);
      assertEquals(0, OverlayGpuBatchManager.liveLayerCount());
      assertEquals(0, OverlayGpuBatchManager.retainedBytes);
      assertTrue(this.fake.live.isEmpty(), "every allocation released on world swap: no leaked GPU memory across warps");
      assertEquals(5, this.fake.releases);
      assertTrue(OverlayGpuBatchManager.epoch() > epoch);
      for (OverlayGpuBatchManager.Layer layer : layers) {
         assertFalse(OverlayGpuBatchManager.isLive(layer));
         assertEquals(0, layer.bytes());
      }
   }

   @Test
   void sameLevelKeepsLayersAndReuploadReleasesTheOldCopy() {
      Object level = new Object();
      OverlayGpuBatchManager.syncWorld(level);
      OverlayGpuBatchManager.Layer layer = OverlayGpuBatchManager.createLayer(0, "re");
      upload(layer, 192);
      OverlayGpuBatchManager.syncWorld(level);
      assertTrue(OverlayGpuBatchManager.isLive(layer), "same level: retained");
      upload(layer, 384);
      assertEquals(1, this.fake.live.size(), "re-upload frees the previous copy");
      assertEquals(384, OverlayGpuBatchManager.retainedBytes);
      OverlayGpuBatchManager.release(layer);
      assertTrue(this.fake.live.isEmpty());
      assertEquals(0, OverlayGpuBatchManager.retainedBytes);
   }

   @Test
   void layerQueuedAfterItsLevelWasSwappedIsRefusedAndCounted() {
      OverlayGpuBatchManager.beginFrame(null, 0, 64, 0, 0f, 0f, -1f, true);
      OverlayGpuBatchManager.Layer layer = OverlayGpuBatchManager.createLayer(3, "stale");
      upload(layer, 96);
      OverlayGpuBatchManager.clearAll(); // Aeterna.onWorldSwap
      OverlayGpuBatchManager.beginFrame(null, 0, 64, 0, 0f, 0f, -1f, true);
      long before = OverlayGpuBatchManager.tripStaleQueued;
      assertEquals(OverlayGpuBatchManager.R_STALE, OverlayGpuBatchManager.queue(layer, -1));
      assertEquals(before + 1, OverlayGpuBatchManager.tripStaleQueued);
      assertEquals(0, OverlayGpuBatchManager.frameLayerCount(), "a stale layer never reaches the draw list");
   }

   @Test
   void queueOutsideAFrameOrOffThreadFallsBack() {
      OverlayGpuBatchManager.Layer layer = OverlayGpuBatchManager.createLayer(1, "noframe");
      upload(layer, 96);
      assertEquals(OverlayGpuBatchManager.R_NO_FRAME, OverlayGpuBatchManager.queue(layer, -1));
      OverlayGpuBatchManager.beginFrame(null, 0, 64, 0, 0f, 0f, -1f, true);
      this.fake.renderThread = false;
      assertEquals(OverlayGpuBatchManager.R_OFF_THREAD, OverlayGpuBatchManager.queue(layer, -1));
      this.fake.renderThread = true;
      OverlayGpuBatchManager.enabled = false;
      assertEquals(OverlayGpuBatchManager.R_DISABLED, OverlayGpuBatchManager.queue(layer, -1));
      OverlayGpuBatchManager.enabled = true;
      OverlayGpuBatchManager.autoOff = true;
      assertEquals(OverlayGpuBatchManager.R_AUTO_OFF, OverlayGpuBatchManager.queue(layer, -1));
   }

   @Test
   void uploadOffTheRenderThreadIsATripwire() {
      OverlayGpuBatchManager.Layer layer = OverlayGpuBatchManager.createLayer(2, "thread");
      this.fake.renderThread = false;
      long before = OverlayGpuBatchManager.tripOffThread;
      assertEquals(OverlayGpuBatchManager.R_OFF_THREAD, upload(layer, 96));
      assertEquals(before + 1, OverlayGpuBatchManager.tripOffThread);
      assertEquals(0, this.fake.allocations);
   }

   @Test
   void seeThroughPhaseIsNeverAClassifierResult() {
      assertEquals(GpuPassPhase.values().length - 1, GpuPassPhase.SEE_THROUGH.ordinal(), "appended: existing per-phase arrays keep their indices");
      assertTrue(GpuPassPhase.SEE_THROUGH.bit() > GpuPassPhase.OUTLINE.bit());
   }

   @Test
   void originFloorsTowardNegativeInfinityAndClamps() {
      assertEquals(-1, OverlayGpuBatchManager.floorInt(-0.5));
      assertEquals(29_999_000, OverlayGpuBatchManager.floorInt(29_999_000.9));
      assertEquals(Integer.MIN_VALUE, OverlayGpuBatchManager.floorInt(-1e300));
   }
}
