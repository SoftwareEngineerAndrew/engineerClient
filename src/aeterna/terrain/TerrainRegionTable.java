package io.github.aeterna.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.aeterna.Aeterna;
import java.nio.ByteBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Audit P1: the direct encoding's region table. One ivec4 per Sodium region id = (originX, originY, originZ, creationTime - base),
 * a GPU texel buffer (u_RegionTable, RGBA32_SINT) plus a CPU mirror (what was uploaded; the shadow verifier reads it).
 *
 * Written only when a region first draws with its id (an identity check per prepared batch, no per-frame data write): Sodium's
 * region ids are pooled ints (IntPool, lowest free first) that a region keeps for its whole life, origin and creation time are final.
 * Uploads go through CommandEncoder.writeToBuffer from DefaultChunkRenderer.prepare (no render pass open), so they are ordered on the
 * GPU queue after earlier frames' reads of a reused id (a host write into a mapped table could race frames still in flight).
 *
 * Capacity starts at Sodium's own region bound for this render distance (UniformBufferManager: regionsX * regionsY * regionsX * 2)
 * and grows by Sodium's own rule (max(2x, needed), UniformBufferManager.resizeIfNeeded), capped at the Vulkan minimum
 * maxTexelBufferElements. Render thread only.
 */
public final class TerrainRegionTable {
   private TerrainRegionTable() {
   }

   private static @Nullable GpuBuffer buffer;
   private static int capacity;
   private static RenderRegion[] owners = new RenderRegion[0];
   private static @Nullable ByteBuffer mirror;
   private static long base = Long.MIN_VALUE;
   private static int live;
   private static final ByteBuffer ENTRY = MemoryUtil.memAlloc(TerrainMdiEncoding.TABLE_ENTRY_BYTES);

   public static @Nullable GpuBuffer buffer() {
      return buffer;
   }

   public static int capacity() {
      return capacity;
   }

   public static long base() {
      return base;
   }

   public static boolean owns(int id, RenderRegion region) {
      return id >= 0 && id < capacity && owners[id] == region;
   }

   /** Mirror address of entry {@code id} (shadow verifier), 0 when absent. */
   public static long mirrorEntry(int id) {
      ByteBuffer m = mirror;
      return m == null || id < 0 || id >= capacity ? 0L : MemoryUtil.memAddress(m) + (long)id * TerrainMdiEncoding.TABLE_ENTRY_BYTES;
   }

   /** Sodium's region bound (UniformBufferManager constructor) for the current render distance and level height. */
   static int sodiumRegionBound() {
      Minecraft mc = Minecraft.getInstance();
      if (mc.level == null) {
         return 0;
      }
      int renderDistance = mc.options.getEffectiveRenderDistance();
      int diameter = 2 * renderDistance + 1;
      int vertical = mc.level.getMaxSectionY() - mc.level.getMinSectionY() + 1;
      int regionsX = (diameter + 16 - 2) / 8;
      int regionsY = (vertical + 8 - 2) / 4;
      return regionsX * regionsY * regionsX * 2;
   }

   /**
    * DefaultChunkRenderer.prepare HEAD: rebase when `now` would leave int range (once per ~12 days of session; rewrites every live
    * entry). Sets the base on first use.
    */
   public static void onPrepareBegin(long now) {
      if (base == Long.MIN_VALUE) {
         base = now;
         return;
      }
      // half the int range: both now - base and creationTime - base of any live region stay representable
      if (now - base > (1L << 30)) {
         rebase(now);
      }
   }

   /** Prepare time: entry {@code id} describes {@code region}. False = the table could not be written (counted, logged). */
   public static boolean sync(RenderRegion region, int id, long now) {
      if (id < capacity && owners[id] == region) {
         return true;
      }
      if (base == Long.MIN_VALUE) {
         base = now;
      }
      if (!ensureCapacity(id)) {
         return false;
      }
      long creationRel = TerrainMdiEncoding.relMillis(region.getCreationTime(), base);
      if (creationRel == Long.MIN_VALUE) {
         rebase(now);
         creationRel = TerrainMdiEncoding.relMillis(region.getCreationTime(), base);
         if (creationRel == Long.MIN_VALUE) {
            TerrainDrawStats.tableSyncFailures++;
            return false;
         }
      }
      long at = MemoryUtil.memAddress(mirror) + (long)id * TerrainMdiEncoding.TABLE_ENTRY_BYTES;
      TerrainMdiEncoding.writeTableEntry(at, region.getOriginX(), region.getOriginY(), region.getOriginZ(), (int)creationRel);
      try {
         MemoryUtil.memCopy(at, MemoryUtil.memAddress(ENTRY), TerrainMdiEncoding.TABLE_ENTRY_BYTES);
         ENTRY.clear();
         RenderSystem.getDevice().createCommandEncoder()
            .writeToBuffer(buffer.slice((long)id * TerrainMdiEncoding.TABLE_ENTRY_BYTES, TerrainMdiEncoding.TABLE_ENTRY_BYTES), ENTRY);
      } catch (Throwable t) {
         owners[id] = null;
         TerrainDrawStats.tableSyncFailures++;
         if (TerrainDrawStats.logAllowed()) {
            Aeterna.LOG.error("[TerrainDraw][Table] kind=writeFailed id={} total={}", id, TerrainDrawStats.tableSyncFailures, t);
         }
         return false;
      }
      if (owners[id] == null) {
         live++;
      }
      owners[id] = region;
      TerrainDrawStats.tableWrites++;
      TerrainDrawStats.tableEntriesLive = live;
      return true;
   }

   private static boolean ensureCapacity(int id) {
      if (id < capacity && buffer != null && !buffer.isClosed()) {
         return true;
      }
      if (id >= TerrainMdiEncoding.TABLE_MAX_ENTRIES) {
         return false;
      }
      int want = capacity == 0 ? Math.max(sodiumRegionBound(), id + 1) : Math.max(capacity * 2, id + 1);
      want = Math.min(want, TerrainMdiEncoding.TABLE_MAX_ENTRIES);
      GpuBuffer next;
      try {
         next = RenderSystem.getDevice().createBuffer(() -> "EngineerClient terrain region table",
            GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST, (long)want * TerrainMdiEncoding.TABLE_ENTRY_BYTES);
      } catch (Throwable t) {
         TerrainDrawStats.tableSyncFailures++;
         Aeterna.LOG.error("[TerrainDraw][Table] kind=createFailed entries={}", want, t);
         return false;
      }
      ByteBuffer m = mirror == null ? MemoryUtil.memCalloc(want * TerrainMdiEncoding.TABLE_ENTRY_BYTES) : MemoryUtil.memRealloc(mirror, want * TerrainMdiEncoding.TABLE_ENTRY_BYTES);
      if (mirror != null) {
         MemoryUtil.memSet(MemoryUtil.memAddress(m) + (long)capacity * TerrainMdiEncoding.TABLE_ENTRY_BYTES, 0, (long)(want - capacity) * TerrainMdiEncoding.TABLE_ENTRY_BYTES);
      }
      mirror = m;
      RenderRegion[] o = java.util.Arrays.copyOf(owners, want);
      int old = capacity;
      GpuBuffer prev = buffer;
      buffer = next;
      capacity = want;
      owners = o;
      if (prev != null) {
         // GpuBuffer.close defers destruction past the submissions that use it
         prev.close();
         TerrainDrawStats.tableGrows++;
      }
      // the new buffer starts undefined: upload the whole mirror (owned entries keep their values, the rest are zero = never drawn)
      try {
         m.clear();
         m.limit(want * TerrainMdiEncoding.TABLE_ENTRY_BYTES);
         RenderSystem.getDevice().createCommandEncoder().writeToBuffer(next.slice(), m);
      } catch (Throwable t) {
         java.util.Arrays.fill(owners, null);
         live = 0;
         TerrainDrawStats.tableSyncFailures++;
         Aeterna.LOG.error("[TerrainDraw][Table] kind=uploadFailed entries={}", want, t);
      } finally {
         m.clear();
      }
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[TerrainDraw][Table] kind={} fromEntries={} toEntries={} sodiumBound={} live={}", prev == null ? "create" : "grow", old, want,
            sodiumRegionBound(), live);
      }
      return true;
   }

   private static void rebase(long now) {
      long oldBase = base;
      base = now;
      TerrainDrawStats.tableRebases++;
      if (mirror == null) {
         return;
      }
      for (int id = 0; id < capacity; id++) {
         RenderRegion r = owners[id];
         if (r == null) {
            continue;
         }
         long rel = TerrainMdiEncoding.relMillis(r.getCreationTime(), base);
         long at = MemoryUtil.memAddress(mirror) + (long)id * TerrainMdiEncoding.TABLE_ENTRY_BYTES;
         if (rel == Long.MIN_VALUE) {
            owners[id] = null;
            live--;
            continue;
         }
         MemoryUtil.memPutInt(at + 12L, (int)rel);
      }
      try {
         mirror.clear();
         RenderSystem.getDevice().createCommandEncoder().writeToBuffer(buffer.slice(), mirror);
      } catch (Throwable t) {
         java.util.Arrays.fill(owners, null);
         live = 0;
         TerrainDrawStats.tableSyncFailures++;
         Aeterna.LOG.error("[TerrainDraw][Table] kind=rebaseUploadFailed", t);
      } finally {
         mirror.clear();
      }
      TerrainDrawStats.tableEntriesLive = live;
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[TerrainDraw][Table] kind=rebase fromBase={} toBase={} live={}", oldBase, base, live);
      }
   }

   /** Sodium renderer deleted (world swap / disconnect / reload): its regions and ids are gone; drop every reference. */
   public static void clearOwners() {
      java.util.Arrays.fill(owners, null);
      live = 0;
      TerrainDrawStats.tableEntriesLive = 0;
   }

   /** Disconnect / MDI switched off: free the GPU buffer and the mirror. */
   public static void close() {
      clearOwners();
      GpuBuffer b = buffer;
      buffer = null;
      capacity = 0;
      owners = new RenderRegion[0];
      if (b != null) {
         b.close();
      }
      if (mirror != null) {
         MemoryUtil.memFree(mirror);
         mirror = null;
      }
      base = Long.MIN_VALUE;
   }
}
