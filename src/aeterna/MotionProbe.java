package io.github.aeterna;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;

public final class MotionProbe {
   public static boolean active;
   private static long start;
   private static int frame;
   private static StringBuilder out = new StringBuilder();

   private MotionProbe() {}

   public static void start() {
      out = new StringBuilder("kind,t_ms,frame,id,x,y,z,cached\n");
      start = System.nanoTime();
      frame = 0;
      active = true;
   }

   public static void newFrame() {
      if (!active) return;
      frame++;
      long t = System.nanoTime() - start;
      out.append("F,").append(t / 1_000_000.0).append(',').append(frame).append(",,,,,\n");
      if (t > 20_000_000_000L) finish();
   }

   public static void drawn(Entity entity, EntityRenderState state, boolean cached) {
      if (!active || !(entity instanceof ClientAvatarEntity) || entity instanceof LocalPlayer) return;
      Minecraft mc = Minecraft.getInstance();
      if (mc.player != null && mc.player.distanceToSqr(entity) <= 2304.0) {
         out.append("D,").append((System.nanoTime() - start) / 1_000_000.0).append(',').append(frame)
            .append(',').append(entity.getId()).append(',').append(state.x).append(',').append(state.y)
            .append(',').append(state.z).append(',').append(cached ? 1 : 0).append('\n');
      }
   }

   public static void packet(String kind, int id) {
      if (active) {
         out.append(kind).append(',').append((System.nanoTime() - start) / 1_000_000.0).append(',').append(frame).append(',').append(id).append(",,,,\n");
      }
   }

   private static void finish() {
      active = false;
      String name = "aeterna-probe-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("HHmmss")) + "-" + (Aeterna.enabled ? "on" : "off") + ".csv";
      Path path = FabricLoader.getInstance().getGameDir().resolve(name);
      String msg;
      try {
         Files.writeString(path, out);
         msg = "Probe done: " + name;
      } catch (IOException e) {
         msg = "Probe failed to save: " + e.getMessage();
      }
      out = new StringBuilder();
      Aeterna.LOG.info(msg);
      Minecraft mc = Minecraft.getInstance();
      if (mc.player != null) mc.player.sendSystemMessage(Component.literal("[Aeterna] " + msg));
   }
}
