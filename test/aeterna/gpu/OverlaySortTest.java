package io.github.aeterna.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

// Classic-transparency quad sort of retained overlays = vanilla's sortOnUpload (MeshData centroids, DISTANCE_TO_ORIGIN, stable),
// see-through instance runs in submission order, ring capacity rule.
final class OverlaySortTest {
   @Test
   void sortKeysGiveVanillaOrderIncludingTies() {
      Random rnd = new Random(7);
      int n = 400;
      CompactVectorArray v = new CompactVectorArray(n);
      long[] keys = new long[n];
      for (int i = 0; i < n; i++) {
         // coarse grid: many exact distance ties, which vanilla's stable merge sort keeps in index order
         float x = rnd.nextInt(9) - 4;
         float y = rnd.nextInt(9) - 4;
         float z = rnd.nextInt(9) - 4;
         v.set(i, x, y, z);
         keys[i] = OverlayGpuBatchManager.sortKey(x, y, z, i);
      }
      int[] vanilla = VertexSorting.DISTANCE_TO_ORIGIN.sort(v);
      Arrays.sort(keys);
      int[] ours = new int[n];
      for (int i = 0; i < n; i++) {
         ours[i] = (int)keys[i];
      }
      assertArrayEquals(vanilla, ours);
   }

   @Test
   void centroidsMatchMeshData() {
      int stride = DefaultVertexFormat.POSITION_COLOR.getVertexSize();
      int quads = 6;
      ByteBuffer b = ByteBuffer.allocateDirect(quads * 4 * stride).order(ByteOrder.nativeOrder());
      Random rnd = new Random(3);
      for (int i = 0; i < quads * 4; i++) {
         b.putFloat(i * stride, rnd.nextFloat() * 10 - 5).putFloat(i * stride + 4, rnd.nextFloat()).putFloat(i * stride + 8, rnd.nextFloat() * 3);
      }
      CompactVectorArray ref = new CompactVectorArray(quads);
      MeshData.decodeQuadCentroids(b, quads * 4, DefaultVertexFormat.POSITION_COLOR, ref, 0);
      float[] ours = OverlayGpuBatchManager.quadCentroids(b, 0, stride, quads, null);
      for (int q = 0; q < quads; q++) {
         assertEquals(ref.getX(q), ours[q * 3]);
         assertEquals(ref.getY(q), ours[q * 3 + 1]);
         assertEquals(ref.getZ(q), ours[q * 3 + 2]);
      }
   }

   // the skip test: the stored permutation is still ascending exactly when a fresh sort returns it
   @Test
   void lastOrderHoldsExactlyWhenASortReturnsIt() {
      Random rnd = new Random(11);
      for (int round = 0; round < 500; round++) {
         int n = 1 + rnd.nextInt(12);
         long[] keys = new long[n];
         for (int i = 0; i < n; i++) {
            keys[i] = OverlayGpuBatchManager.sortKey(rnd.nextInt(5) - 2, rnd.nextInt(3), rnd.nextInt(5) - 2, i);
         }
         long[] sorted = keys.clone();
         Arrays.sort(sorted);
         int[] perm = new int[n + 3];
         for (int i = 0; i < n; i++) {
            perm[i + 3] = (int)sorted[i];
         }
         assertEquals(true, OverlayGpuBatchManager.ascendingAlong(keys, perm, n + 3, 3, n));
         for (int i = 0; i < n; i++) {
            keys[i] = OverlayGpuBatchManager.sortKey(rnd.nextInt(5) - 2, rnd.nextInt(3), rnd.nextInt(5) - 2, i);
         }
         long[] again = keys.clone();
         Arrays.sort(again);
         boolean same = true;
         for (int i = 0; i < n; i++) {
            same &= (int)again[i] == perm[i + 3];
         }
         assertEquals(same, OverlayGpuBatchManager.ascendingAlong(keys, perm, n + 3, 3, n));
      }
   }

   @Test
   void ringCapacityIsNextPowerOfTwo() {
      assertEquals(4096, OverlayStreamRing.capacityFor(10, 4096));
      assertEquals(8192, OverlayStreamRing.capacityFor(4097, 4096));
      assertEquals(8192, OverlayStreamRing.capacityFor(8192, 64));
   }
}
