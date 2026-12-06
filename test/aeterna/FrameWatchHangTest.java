package io.github.aeterna;

import java.io.StringWriter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FrameWatchHangTest {
   @Test
   void writesEveryThreadButTheSamplerWithStateAndStack() throws Exception {
      Thread present = new Thread(() -> {}, "Polydium, Present");
      Thread render = new Thread(() -> {}, "Render thread");
      Thread self = Thread.currentThread();
      Map<Thread, StackTraceElement[]> stacks = new LinkedHashMap<>();
      stacks.put(render, new StackTraceElement[]{
         new StackTraceElement("com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder", "submit", null, 230),
         new StackTraceElement("net.minecraft.client.Minecraft", "renderFrame", null, 1399)
      });
      stacks.put(self, new StackTraceElement[]{new StackTraceElement("x", "y", null, 1)});
      stacks.put(present, new StackTraceElement[]{new StackTraceElement("org.lwjgl.vulkan.KHRSwapchain", "vkQueuePresentKHR", null, 1)});
      StringWriter out = new StringWriter();
      FrameWatch.writeHang(out, 1000L, 42L, 1250.5, stacks, self);
      assertEquals(
         "H,1000,42,1250.5,Render thread,NEW,com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder.submit;net.minecraft.client.Minecraft.renderFrame\n"
            + "H,1000,42,1250.5,Polydium  Present,NEW,org.lwjgl.vulkan.KHRSwapchain.vkQueuePresentKHR\n",
         out.toString()
      );
   }
}
