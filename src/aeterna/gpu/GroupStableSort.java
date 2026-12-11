package io.github.aeterna.gpu;

import java.util.List;

/**
 * P08: a stable sort by (a, b, c, order) of a list whose order is already non-decreasing in list order (RetainedTextEngine's PASS:
 * enqueued in FRAME order, which is sorted back to front) is exactly a stable grouping by (a, b, c), groups in key order. That is
 * O(n + g^2) for g groups (g = distinct pipeline / render type / slab combinations; list must be random access) instead of O(n log n) comparisons. The precondition is checked on every call; if it fails the caller
 * runs its comparison sort (counted). Keys are read through a static accessor (no allocation); one instance per caller, reused.
 */
public final class GroupStableSort<T> {
   public interface Keys<T> {
      int a(T t);

      int b(T t);

      int c(T t);

      int order(T t);
   }

   public static long sorts;
   public static long fallbacks;
   public static long elements;

   private int[] table = new int[64];
   private int[] ka = new int[16];
   private int[] kb = new int[16];
   private int[] kc = new int[16];
   private int[] count = new int[16];
   private int[] rank = new int[16];
   private int[] groupOf = new int[64];
   private Object[] tmp = new Object[64];

   /** Groups list in place; false (list untouched) when its order is not non-decreasing. */
   @SuppressWarnings("unchecked")
   public boolean sort(List<T> list, Keys<T> k) {
      int n = list.size();
      if (n < 2) {
         return true;
      }
      if (groupOf.length < n) {
         groupOf = new int[Integer.highestOneBit(n - 1) << 1];
         tmp = new Object[groupOf.length];
      }
      int cap = Integer.highestOneBit(Math.max(16, n) - 1) << 2;
      if (table.length < cap) {
         table = new int[cap];
      }
      // only the part this call needs is cleared: a big frame earlier must not make every later call clear its whole table
      int mask = cap - 1;
      java.util.Arrays.fill(table, 0, cap, -1);
      int groups = 0;
      int prevOrder = Integer.MIN_VALUE;
      for (int i = 0; i < n; i++) {
         T t = list.get(i);
         int o = k.order(t);
         if (o < prevOrder) {
            fallbacks++;
            return false;
         }
         prevOrder = o;
         int a = k.a(t), b = k.b(t), c = k.c(t);
         int h = mix(a, b, c) & mask;
         int g;
         while (true) {
            g = table[h];
            if (g < 0) {
               if (groups == ka.length) {
                  grow();
               }
               g = groups++;
               ka[g] = a;
               kb[g] = b;
               kc[g] = c;
               count[g] = 0;
               table[h] = g;
               break;
            }
            if (ka[g] == a && kb[g] == b && kc[g] == c) {
               break;
            }
            h = h + 1 & mask;
         }
         count[g]++;
         groupOf[i] = g;
      }
      // groups in key order (insertion sort over g; g is the number of distinct pipeline / render type / slab combinations)
      for (int g = 0; g < groups; g++) {
         rank[g] = g;
      }
      for (int i = 1; i < groups; i++) {
         int r = rank[i];
         int j = i - 1;
         while (j >= 0 && less(r, rank[j])) {
            rank[j + 1] = rank[j];
            j--;
         }
         rank[j + 1] = r;
      }
      // start offset of each group, in key order (count[] becomes the running write position)
      int pos = 0;
      for (int i = 0; i < groups; i++) {
         int g = rank[i];
         int c = count[g];
         count[g] = pos;
         pos += c;
      }
      for (int i = 0; i < n; i++) {
         tmp[count[groupOf[i]]++] = list.get(i);
      }
      for (int i = 0; i < n; i++) {
         list.set(i, (T)tmp[i]);
         tmp[i] = null;
      }
      sorts++;
      elements += n;
      return true;
   }

   private boolean less(int x, int y) {
      int c = Integer.compare(ka[x], ka[y]);
      if (c == 0) {
         c = Integer.compare(kb[x], kb[y]);
      }
      if (c == 0) {
         c = Integer.compare(kc[x], kc[y]);
      }
      return c < 0;
   }

   private void grow() {
      int m = ka.length << 1;
      ka = java.util.Arrays.copyOf(ka, m);
      kb = java.util.Arrays.copyOf(kb, m);
      kc = java.util.Arrays.copyOf(kc, m);
      count = java.util.Arrays.copyOf(count, m);
      rank = java.util.Arrays.copyOf(rank, m);
   }

   private static int mix(int a, int b, int c) {
      int h = a * 0x9E3779B1 ^ b * 0x85EBCA77 ^ c * 0xC2B2AE3D;
      return h ^ h >>> 15;
   }
}
