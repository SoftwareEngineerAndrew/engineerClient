package io.github.aeterna;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.jspecify.annotations.Nullable;

/**
 * /aeterna probe: 20 s of every drawn position of the living entities (players and mobs, not you) within 48 blocks, the movement
 * packets that reached them, and each Render Time glide restart. Streams to aeterna-probe-HHmmss-on|off.csv in the game folder.
 * Rows: F = frame start; D = drawn state (x,y,z = the position the frame drew); M/R/T/... = packets (ClientPacketListenerProbeMixin);
 * G = Render Time glide restart (x,y,z = new target, glideMs = planned length, lateMs = packet arrival minus the previous glide's
 * planned end: negative = cut short, positive = the mob stood at its target that long; empty = no previous glide).
 * Was players only and buffered in memory: mobs (the Render Time question) were never recorded.
 */
public final class MotionProbe {
   private static final long LENGTH_NANOS = 20_000_000_000L;
   // 48 blocks
   private static final double RANGE_SQ = 2304.0;
   private static final String HEADER = "kind,t_ms,frame,id,x,y,z,cached,bodyRot,headYaw,pitch,walkPos,type,glideMs,lateMs\n";
   public static boolean active;
   private static long start;
   private static int frame;
   private static long rows;
   private static @Nullable BufferedWriter out;
   private static @Nullable Path path;
   private static final StringBuilder row = new StringBuilder(160);

   private MotionProbe() {
   }

   public static void start() {
      if (active) {
         finish();
      }
      String name = "aeterna-probe-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("HHmmss")) + "-" + (Aeterna.enabled ? "on" : "off")
         + "-" + MobInterpolation.modeName(MobInterpolation.mode) + ".csv";
      path = FabricLoader.getInstance().getGameDir().resolve(name);
      try {
         out = Files.newBufferedWriter(path);
         out.write(HEADER);
      } catch (IOException e) {
         out = null;
         tell("Probe failed to open " + name + ": " + e.getMessage());
         return;
      }
      start = System.nanoTime();
      frame = 0;
      rows = 0L;
      active = true;
      Aeterna.LOG.info("[Aeterna][PROBE][START] file={} mode={}", name, MobInterpolation.modeName(MobInterpolation.mode));
   }

   public static void newFrame() {
      if (active) {
         frame++;
         long t = System.nanoTime() - start;
         begin("F", t).append(",,,,,,,,,,,,\n");
         flushRow();
         if (t > LENGTH_NANOS) {
            finish();
         }
      }
   }

   public static void drawn(Entity entity, EntityRenderState state, boolean cached) {
      if (!active || !(entity instanceof LivingEntity) || entity instanceof LocalPlayer) {
         return;
      }
      Minecraft mc = Minecraft.getInstance();
      if (mc.player == null || mc.player.distanceToSqr(entity) > RANGE_SQ) {
         return;
      }
      StringBuilder sb = begin("D", System.nanoTime() - start).append(',').append(entity.getId()).append(',')
         .append(state.x).append(',').append(state.y).append(',').append(state.z).append(',').append(cached ? 1 : 0);
      // pose next to position: a live state's pose must come from the same frame as its position
      if (state instanceof LivingEntityRenderState living) {
         sb.append(',').append(living.bodyRot).append(',').append(living.yRot).append(',').append(living.xRot).append(',').append(living.walkAnimationPos);
      } else {
         sb.append(",,,,");
      }
      sb.append(',').append(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath()).append(",,\n");
      flushRow();
   }

   public static void packet(String kind, int id) {
      if (active) {
         begin(kind, System.nanoTime() - start).append(',').append(id).append(",,,,,,,,,,,\n");
         flushRow();
      }
   }

   /** Render Time glide restart; lateNs = Long.MIN_VALUE when there was no previous glide to compare. */
   public static void glide(Entity entity, double tx, double ty, double tz, long durationNs, long lateNs) {
      if (!active) {
         return;
      }
      Minecraft mc = Minecraft.getInstance();
      if (mc.player == null || mc.player.distanceToSqr(entity) > RANGE_SQ) {
         return;
      }
      StringBuilder sb = begin("G", System.nanoTime() - start).append(',').append(entity.getId()).append(',')
         .append(tx).append(',').append(ty).append(',').append(tz).append(",,,,,,")
         .append(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath()).append(',').append(durationNs / 1e6).append(',');
      if (lateNs != Long.MIN_VALUE) {
         sb.append(lateNs / 1e6);
      }
      sb.append('\n');
      flushRow();
   }

   private static StringBuilder begin(String kind, long tNs) {
      row.setLength(0);
      return row.append(kind).append(',').append(tNs / 1e6).append(',').append(frame);
   }

   private static void flushRow() {
      BufferedWriter w = out;
      if (w == null) {
         return;
      }
      try {
         w.append(row);
         rows++;
      } catch (IOException e) {
         Aeterna.LOG.warn("[Aeterna][PROBE][WRITE_FAIL] {}", e.toString());
         finish();
      }
   }

   private static void finish() {
      active = false;
      BufferedWriter w = out;
      out = null;
      String name = path == null ? "?" : path.getFileName().toString();
      String message;
      try {
         if (w != null) {
            w.close();
         }
         message = "Probe done: " + name + " (" + rows + " rows)";
      } catch (IOException e) {
         message = "Probe failed to save: " + e.getMessage();
      }
      Aeterna.LOG.info("[Aeterna][PROBE][DONE] file={} rows={}", name, rows);
      tell(message);
   }

   private static void tell(String message) {
      Minecraft mc = Minecraft.getInstance();
      if (mc.player != null) {
         mc.player.sendSystemMessage(Component.literal("[Aeterna] " + message));
      }
   }
}
