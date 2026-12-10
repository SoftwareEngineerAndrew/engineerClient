package io.github.aeterna.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

// Mesh.isRetired caches "all slices open" per GpuVertexSlabPool.closeEpoch: it re-checks the slices only after a release or
// slab retire, and must still see the closed slice as soon as one happens.
class TextMeshRetiredEpochTest {
   private static final boolean[] CLOSED = new boolean[1];

   private static GpuBuffer buffer() {
      return (GpuBuffer)Proxy.newProxyInstance(GpuBuffer.class.getClassLoader(), new Class<?>[]{GpuBuffer.class}, (p, m, a) -> switch (m.getName()) {
         case "isClosed" -> CLOSED[0];
         case "size" -> 1024L;
         case "usage" -> 0;
         case "hashCode" -> System.identityHashCode(p);
         case "equals" -> p == a[0];
         default -> null;
      });
   }

   private static RetainedTextEngine.Slice slice(GpuVertexSlabPool.Allocation alloc) throws Exception {
      Field f = Unsafe.class.getDeclaredField("theUnsafe");
      f.setAccessible(true);
      RetainedTextEngine.Slice s = (RetainedTextEngine.Slice)((Unsafe)f.get(null)).allocateInstance(RetainedTextEngine.Slice.class);
      Field a = RetainedTextEngine.Slice.class.getDeclaredField("alloc");
      a.setAccessible(true);
      a.set(s, alloc);
      return s;
   }

   @Test
   void openCachedUntilRelease() throws Exception {
      GpuVertexSlabPool.Slab slab = new GpuVertexSlabPool.Slab("test", buffer());
      slab.liveAllocs = 3;
      GpuVertexSlabPool.Allocation a = new GpuVertexSlabPool.Allocation(slab, slab.buffer, 0, 64);
      GpuVertexSlabPool.Allocation b = new GpuVertexSlabPool.Allocation(slab, slab.buffer, 64, 64);
      RetainedTextEngine.Mesh mesh = new RetainedTextEngine.Mesh(new RetainedTextEngine.Slice[]{slice(a)}, 64);

      assertFalse(mesh.isRetired());
      // a buffer closing without a release is outside the contract; the cache answers from the epoch
      CLOSED[0] = true;
      assertFalse(mesh.isRetired());
      CLOSED[0] = false;

      long epoch = GpuVertexSlabPool.closeEpoch;
      b.release();
      assertEquals(epoch + 1, GpuVertexSlabPool.closeEpoch);
      assertFalse(mesh.isRetired(), "another allocation's release re-checks and finds this one open");

      a.release();
      assertTrue(mesh.isRetired(), "own release is seen on the next call");
      assertTrue(mesh.isRetired());
   }
}
