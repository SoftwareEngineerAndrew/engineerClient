package io.github.aeterna.gpu;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Stable List sort without allocation, for the per-frame draw lists. ArrayList.sort is TimSort, which allocates a merge buffer on
 * every call of 32+ elements (prof R2: name tags in the hub). Same order as List.sort for any comparator: a presorted check, then
 * insertion-sorted runs of {@link #RUN} and bottom-up merges between two arrays the instance keeps (grown, never shrunk, cleared after
 * each sort so nothing stays pinned). One instance per call site, render thread.
 */
public final class StableSort {
   // the classic insertion/merge crossover (TimSort uses 32 as its minimum run); not a tuning knob, any value gives the same order
   static final int RUN = 16;
   public static long sorts;
   public static long presorted;
   public static long sortedElements;
   public static long grows;
   private Object[] a = new Object[64];
   private Object[] b = new Object[64];

   @SuppressWarnings("unchecked")
   public <T> void sort(List<T> list, Comparator<? super T> c) {
      int n = list.size();
      if (n < 2) {
         return;
      }
      sorts++;
      sortedElements += n;
      T prev = list.get(0);
      boolean ordered = true;
      for (int i = 1; i < n; i++) {
         T cur = list.get(i);
         if (c.compare(prev, cur) > 0) {
            ordered = false;
            break;
         }
         prev = cur;
      }
      if (ordered) {
         presorted++;
         return;
      }
      if (this.a.length < n) {
         int cap = Math.max(n, this.a.length << 1);
         this.a = new Object[cap];
         this.b = new Object[cap];
         grows++;
      }
      Object[] src = this.a;
      Object[] dst = this.b;
      for (int i = 0; i < n; i++) {
         src[i] = list.get(i);
      }
      for (int lo = 0; lo < n; lo += RUN) {
         insertion(src, lo, Math.min(lo + RUN, n), c);
      }
      for (int width = RUN; width < n; width <<= 1) {
         for (int lo = 0; lo < n; lo += width << 1) {
            merge(src, dst, lo, Math.min(lo + width, n), Math.min(lo + (width << 1), n), c);
         }
         Object[] t = src;
         src = dst;
         dst = t;
      }
      for (int i = 0; i < n; i++) {
         list.set(i, (T)src[i]);
      }
      Arrays.fill(this.a, 0, n, null);
      Arrays.fill(this.b, 0, n, null);
   }

   @SuppressWarnings("unchecked")
   private static <T> void insertion(Object[] x, int lo, int hi, Comparator<? super T> c) {
      for (int i = lo + 1; i < hi; i++) {
         Object v = x[i];
         int j = i - 1;
         while (j >= lo && c.compare((T)x[j], (T)v) > 0) {
            x[j + 1] = x[j];
            j--;
         }
         x[j + 1] = v;
      }
   }

   // equal elements keep the left run first (stable): the right one is taken only when strictly smaller
   @SuppressWarnings("unchecked")
   private static <T> void merge(Object[] src, Object[] dst, int lo, int mid, int hi, Comparator<? super T> c) {
      if (mid >= hi || c.compare((T)src[mid - 1], (T)src[mid]) <= 0) {
         System.arraycopy(src, lo, dst, lo, hi - lo);
         return;
      }
      int i = lo;
      int j = mid;
      int k = lo;
      while (i < mid && j < hi) {
         dst[k++] = c.compare((T)src[j], (T)src[i]) < 0 ? src[j++] : src[i++];
      }
      while (i < mid) {
         dst[k++] = src[i++];
      }
      while (j < hi) {
         dst[k++] = src[j++];
      }
   }

   public static String json() {
      return "{\"sortsTotal\": " + sorts + ", \"presortedTotal\": " + presorted + ", \"elementsTotal\": " + sortedElements
         + ", \"scratchGrows\": " + grows + "}";
   }
}
