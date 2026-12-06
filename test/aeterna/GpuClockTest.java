package io.github.aeterna;

import com.mojang.renderpearl.api.commands.GpuQueryPool;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class GpuClockTest {
   private final FakeGpu gpu = new FakeGpu();
   private final List<Long> totals = new ArrayList<>();
   private GpuClock.Device real;

   @BeforeEach
   void setUp() throws Exception {
      real = GpuClock.device;
      GpuClock.device = gpu;
      GpuClock.reset();
      setWatch(false);
   }

   @AfterEach
   void tearDown() throws Exception {
      GpuClock.device = real;
      GpuClock.totals = null;
      GpuClock.reset();
      setWatch(false);
   }

   @Test
   void splitGivesEachSegmentToTheMarkThatOpenedIt() {
      long[] stamps = {100, 150, 400, 420, 1000};
      byte[] labels = {GpuClock.OTHER, GpuClock.TERRAIN, GpuClock.ENTITIES, GpuClock.TERRAIN, -1};
      long[] out = new long[GpuClock.LABELS];
      long total = GpuClock.split(stamps, labels, 0, 5, 2.0F, out);
      assertEquals(1800, total);
      assertEquals(100, out[GpuClock.OTHER]);
      assertEquals(500 + 1160, out[GpuClock.TERRAIN]);
      assertEquals(40, out[GpuClock.ENTITIES]);
   }

   @Test
   void splitRejectsTimeGoingBackwards() {
      long[] out = new long[GpuClock.LABELS];
      assertEquals(-1L, GpuClock.split(new long[]{10, 5}, new byte[]{GpuClock.OTHER, -1}, 0, 2, 1.0F, out));
   }

   @Test
   void recorderGetsFrameTotalOnlyOnceTheGpuFinished() {
      GpuClock.totals = totals::add;
      frame(300);
      frame(500);
      assertEquals(List.of(), totals);
      gpu.finishAll();
      frame(700);
      assertEquals(List.of(300L, 500L), totals);
   }

   @Test
   void withoutFrameWatchOnlyTheFrameIsStamped() {
      GpuClock.totals = totals::add;
      GpuClock.frameBegin();
      GpuClock.mark(GpuClock.TERRAIN);
      GpuClock.frameEnd();
      assertEquals(2, gpu.writes);
   }

   @Test
   void frameGoesUntimedWhenEverySlotIsStillOnTheGpu() {
      GpuClock.totals = totals::add;
      for (int i = 0; i < GpuClock.SLOTS; i++) {
         frame(100);
      }
      GpuClock.frameBegin();
      GpuClock.frameEnd();
      assertEquals(1L, GpuClock.untimed);
      gpu.finishAll();
      frame(100);
      assertEquals(GpuClock.SLOTS, totals.size());
   }

   @Test
   void watchGetsPassesAndNestedPassReturnsToItsParent() throws Exception {
      setWatch(true);
      GpuClock.frameBegin();
      gpu.advance(10);
      GpuClock.mark(GpuClock.HUD);
      gpu.advance(20);
      GpuClock.enter(GpuClock.POST);
      gpu.advance(30);
      GpuClock.exit();
      gpu.advance(5);
      GpuClock.frameEnd();
      long written = (long)field("gpuWritten").get(null);
      gpu.finishAll();
      GpuClock.frameBegin();
      assertEquals(written + 1, (long)field("gpuWritten").get(null));
      int i = (int)(written & 1023);
      long[] split = (long[])field("gpuSplit").get(null);
      long[] mine = new long[GpuClock.LABELS];
      System.arraycopy(split, i * GpuClock.LABELS, mine, 0, GpuClock.LABELS);
      long[] want = new long[GpuClock.LABELS];
      want[GpuClock.OTHER] = 10;
      want[GpuClock.HUD] = 25;
      want[GpuClock.POST] = 30;
      assertArrayEquals(want, mine);
      assertEquals(65L, ((long[])field("gpuTotal").get(null))[i]);
   }

   private void frame(long ticks) {
      GpuClock.frameBegin();
      gpu.advance(ticks);
      GpuClock.frameEnd();
   }

   private static Field field(String name) throws Exception {
      Field f = FrameWatch.class.getDeclaredField(name);
      f.setAccessible(true);
      return f;
   }

   private static void setWatch(boolean on) throws Exception {
      field("active").set(null, on);
   }

   private static final class FakeGpu implements GpuClock.Device {
      private long now;
      private long[] values;
      private boolean[] done;
      int writes;

      void advance(long ticks) {
         now += ticks;
      }

      void finishAll() {
         java.util.Arrays.fill(done, true);
      }

      @Override
      public GpuQueryPool create(int size) {
         values = new long[size];
         done = new boolean[size];
         return new GpuQueryPool() {
            @Override
            public int size() {
               return size;
            }

            @Override
            public OptionalLong getValue(int i) {
               return done[i] ? OptionalLong.of(values[i]) : OptionalLong.empty();
            }

            @Override
            public OptionalLong[] getValues(int start, int n) {
               OptionalLong[] out = new OptionalLong[n];
               for (int i = 0; i < n; i++) {
                  out[i] = getValue(start + i);
               }
               return out;
            }

            @Override
            public void close() {
            }
         };
      }

      @Override
      public void stamp(GpuQueryPool pool, int index) {
         values[index] = now;
         done[index] = false;
         writes++;
      }

      @Override
      public float period() {
         return 1.0F;
      }
   }
}
