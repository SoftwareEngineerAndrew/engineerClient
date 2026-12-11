package io.github.aeterna.latency;

import com.adm.features.impl.render.Camera;
import com.mojang.blaze3d.platform.Window;
import io.github.aeterna.Aeterna;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_MouseMotionEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Re-reads queued SDL_EVENT_MOUSE_MOTION events right before GameRenderer.update(DeltaTracker) in-game
 * so fast camera turns render on the same frame instead of waiting for the next frame's pollEvents.
 *
 * <p>Contract: never consumes keys/buttons/scroll/window events, and restores player yRot/xRot/yRotO/xRotO
 * right after GameRenderer.extract while queuing raw (dx, dy) onto MouseHandler.accumulatedDX/Y so the
 * next frame's vanilla turnPlayer consumes them in order and outgoing server packets equal vanilla.
 */
public final class MouseLateLatch {
   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");
   private static final int PEEP_BATCH = 64;
   private static final int MAX_PEEP_ROUNDS = 4;

   public interface MouseAccess {
      double aeterna$accumulatedDX();

      double aeterna$accumulatedDY();

      void aeterna$addAccumulated(double dx, double dy);

      void aeterna$setCursorPos(double x, double y);
   }

   public record TurnDelta(float yawDelta, float pitchDelta) {
   }

   public static volatile boolean enabled = true;

   public static long framesChecked;
   public static long framesLatched;
   public static long eventsLatched;
   public static long guiFramesChecked;
   public static long guiFramesLatched;
   public static long guiEventsLatched;
   public static long shadowChecks;
   public static long shadowMismatches;

   private static SDL_Event.@Nullable Buffer peepBuffer;
   private static long cachedWindowHandle;
   private static int cachedWindowId;

   // Render-only turn preview snapshot (main/render thread only).
   private static boolean previewActive;
   private static @Nullable LocalPlayer previewPlayer;
   private static float savedYRot;
   private static float savedXRot;
   private static float savedYRotO;
   private static float savedXRotO;

   // Shadow parity check: compares our latched turn math against vanilla's real turnPlayer when no new poll motion arrived.
   private static boolean shadowPending;
   private static boolean shadowVerifyActive;
   private static double shadowExpectedAccDx;
   private static double shadowExpectedAccDy;
   private static float shadowExpectedYaw;
   private static float shadowExpectedPitch;

   private MouseLateLatch() {
   }

   /** Exact vanilla MouseHandler.turnPlayer + Entity.turn math (no SmoothDouble). */
   public static TurnDelta computeTurnDelta(
      double dx,
      double dy,
      double sensitivity,
      double zoomScale,
      boolean invertX,
      boolean invertY
   ) {
      double f = sensitivity * 0.6000000238418579 + 0.20000000298023224;
      double mult = (f * f * f) * 8.0;
      double tx = (dx * zoomScale) * mult;
      double ty = (dy * zoomScale) * mult;
      if (invertX) {
         tx = -tx;
      }
      if (invertY) {
         ty = -ty;
      }
      return new TurnDelta((float)tx * 0.15F, (float)ty * 0.15F);
   }

   public static void beginPreview(Minecraft mc, boolean renderLevel) {
      endPreview();
      if (!Aeterna.enabled || !enabled || !renderLevel || !mc.isWindowActive()) {
         return;
      }
      LocalPlayer player = mc.player;
      if (player == null || mc.level == null || mc.gui.screen() != null || mc.gui.overlay() != null) {
         return;
      }
      MouseHandler mh = mc.mouseHandler;
      if (mh == null || !mh.isMouseGrabbed() || InstantMenuCursor.isDeferred()) {
         return;
      }
      if (mc.options.smoothCamera || (mc.options.getCameraType().isFirstPerson() && player.isScoping())) {
         return;
      }
      Window window = mc.getWindow();
      long handle = window == null ? 0L : window.handle();
      if (handle == 0L) {
         return;
      }
      if (handle != cachedWindowHandle) {
         cachedWindowHandle = handle;
         cachedWindowId = SDLVideo.SDL_GetWindowID(handle);
      }

      framesChecked++;
      SDL_Event.Buffer buf = peepBuffer();
      SDLEvents.SDL_PumpEvents();
      double rawDx = 0.0;
      double rawDy = 0.0;
      double lastX = 0.0;
      double lastY = 0.0;
      boolean anyForWindow = false;
      int rounds = 0;
      while (rounds++ < MAX_PEEP_ROUNDS) {
         buf.clear();
         int n = SDLEvents.SDL_PeepEvents(buf, SDLEvents.SDL_GETEVENT, SDLEvents.SDL_EVENT_MOUSE_MOTION, SDLEvents.SDL_EVENT_MOUSE_MOTION);
         if (n <= 0) {
            break;
         }
         for (int i = 0; i < n; i++) {
            SDL_Event ev = buf.get(i);
            SDL_MouseMotionEvent m = ev.motion();
            if (cachedWindowId != 0 && m.windowID() != cachedWindowId) {
               SDLEvents.SDL_PushEvent(ev);
               continue;
            }
            rawDx += m.xrel();
            rawDy += m.yrel();
            lastX = m.x();
            lastY = m.y();
            anyForWindow = true;
            eventsLatched++;
         }
         if (n < PEEP_BATCH) {
            break;
         }
      }
      if (!anyForWindow || (rawDx == 0.0 && rawDy == 0.0)) {
         if (anyForWindow && mh instanceof MouseAccess acc) {
            acc.aeterna$setCursorPos(lastX, lastY);
         }
         return;
      }

      framesLatched++;
      mc.getFramerateLimitTracker().onInputReceived();
      MouseAccess acc = (MouseAccess)(Object)mh;
      acc.aeterna$setCursorPos(lastX, lastY);
      acc.aeterna$addAccumulated(rawDx, rawDy);

      savedYRot = player.getYRot();
      savedXRot = player.getXRot();
      savedYRotO = player.yRotO;
      savedXRotO = player.xRotO;
      previewPlayer = player;
      previewActive = true;

      double totalDx = acc.aeterna$accumulatedDX();
      double totalDy = acc.aeterna$accumulatedDY();
      double sensitivity = mc.options.sensitivity().get();
      boolean invertX = mc.options.invertMouseX().get();
      boolean invertY = mc.options.invertMouseY().get();
      TurnDelta delta = computeTurnDelta(totalDx, totalDy, sensitivity, Camera.zoomTurnScale(), invertX, invertY);

      player.setYRot(savedYRot + delta.yawDelta());
      player.setXRot(Mth.clamp(savedXRot + delta.pitchDelta(), -90.0F, 90.0F));
      player.yRotO = savedYRotO + delta.yawDelta();
      player.xRotO = Mth.clamp(savedXRotO + delta.pitchDelta(), -90.0F, 90.0F);

      shadowPending = true;
      shadowExpectedAccDx = totalDx;
      shadowExpectedAccDy = totalDy;
      shadowExpectedYaw = player.getYRot();
      shadowExpectedPitch = player.getXRot();
   }

   // Minecraft.renderFrame (26.3 javap): GameRenderer.update -> pick(F) -> GameRenderer.extract, all inside the preview. pick sets
   // mc.hitResult / crosshairPickEntity, which the next tick's attack, use and destroy act on, while that tick's movement packet
   // carries the real rotation: pick must see the rotation vanilla has there (the saved one, vanilla's turn ran before renderFrame),
   // never the preview, or the target would come from a rotation the server was never sent. Pinned by MouseLateLatchPickTest.
   private static float previewYRot;
   private static float previewXRot;
   private static float previewYRotO;
   private static float previewXRotO;
   private static boolean pickSuspended;
   public static long picksSuspended;

   public static void suspendForPick() {
      LocalPlayer player = previewPlayer;
      if (!previewActive || player == null) {
         return;
      }
      previewYRot = player.getYRot();
      previewXRot = player.getXRot();
      previewYRotO = player.yRotO;
      previewXRotO = player.xRotO;
      player.setYRot(savedYRot);
      player.setXRot(savedXRot);
      player.yRotO = savedYRotO;
      player.xRotO = savedXRotO;
      pickSuspended = true;
      picksSuspended++;
   }

   public static void resumeAfterPick() {
      LocalPlayer player = previewPlayer;
      if (!pickSuspended) {
         return;
      }
      pickSuspended = false;
      if (!previewActive || player == null) {
         return;
      }
      player.setYRot(previewYRot);
      player.setXRot(previewXRot);
      player.yRotO = previewYRotO;
      player.xRotO = previewXRotO;
   }

   public static void endPreview() {
      pickSuspended = false;
      if (!previewActive) {
         return;
      }
      previewActive = false;
      LocalPlayer player = previewPlayer;
      previewPlayer = null;
      if (player != null) {
         player.setYRot(savedYRot);
         player.setXRot(savedXRot);
         player.yRotO = savedYRotO;
         player.xRotO = savedXRotO;
      }
   }

   public static void clearShadow() {
      shadowPending = false;
      shadowVerifyActive = false;
   }

   public static void onBeforeVanillaTurn(double accDx, double accDy, Minecraft mc) {
      shadowVerifyActive = false;
      if (!shadowPending || mc.player == null) {
         return;
      }
      if (mc.options.smoothCamera || (mc.options.getCameraType().isFirstPerson() && mc.player.isScoping())) {
         shadowPending = false;
         return;
      }
      // Match only when no extra pollEvents motion arrived between late-latch and vanilla consume.
      if (Math.abs(accDx - shadowExpectedAccDx) < 1e-12 && Math.abs(accDy - shadowExpectedAccDy) < 1e-12) {
         shadowVerifyActive = true;
      } else {
         shadowPending = false;
      }
   }

   public static void onAfterVanillaTurn(@Nullable LocalPlayer player) {
      if (!shadowVerifyActive) {
         return;
      }
      shadowVerifyActive = false;
      shadowPending = false;
      if (player == null) {
         return;
      }
      shadowChecks++;
      float dy = Math.abs(player.getYRot() - shadowExpectedYaw);
      float dp = Math.abs(player.getXRot() - shadowExpectedPitch);
      if (dy > 1e-4F || dp > 1e-4F) {
         shadowMismatches++;
         if (shadowMismatches <= 20) {
            LOG.warn("[LateLatch][Shadow] yaw/pitch mismatch actual=({}, {}) expected=({}, {})",
               player.getYRot(), player.getXRot(), shadowExpectedYaw, shadowExpectedPitch);
         }
      }
   }

   /**
    * Re-reads native OS cursor motion events right before Gui.extractRenderState when a Screen is open so menu hover,
    * tooltips, and slider drags match the real OS hardware cursor on Windows and Linux (X11/Wayland) with zero fake cursor
    * or altered sensitivity.
    */
   public static void latchGuiMotion(Minecraft mc) {
      if (!enabled || mc == null || !mc.isWindowActive() || mc.gui.screen() == null || mc.gui.overlay() != null) {
         return;
      }
      MouseHandler mh = mc.mouseHandler;
      if (mh == null || mh.isMouseGrabbed() || InstantMenuCursor.isDeferred()) {
         return;
      }
      Window window = mc.getWindow();
      long handle = window == null ? 0L : window.handle();
      if (handle == 0L) {
         return;
      }
      int winId = windowIdFor(handle);
      guiFramesChecked++;
      SDL_Event.Buffer buf = peepBuffer();
      SDLEvents.SDL_PumpEvents();
      boolean moved = false;
      int rounds = 0;
      while (rounds++ < MAX_PEEP_ROUNDS) {
         buf.clear();
         int n = SDLEvents.SDL_PeepEvents(buf, SDLEvents.SDL_GETEVENT, SDLEvents.SDL_EVENT_MOUSE_MOTION, SDLEvents.SDL_EVENT_MOUSE_MOTION);
         if (n <= 0) {
            break;
         }
         for (int i = 0; i < n; i++) {
            SDL_Event ev = buf.get(i);
            SDL_MouseMotionEvent m = ev.motion();
            if (winId != 0 && m.windowID() != winId) {
               SDLEvents.SDL_PushEvent(ev);
               continue;
            }
            mh.onMove(handle, m.x(), m.y(), m.xrel(), m.yrel());
            guiEventsLatched++;
            moved = true;
         }
         if (n < PEEP_BATCH) {
            break;
         }
      }
      if (moved) {
         guiFramesLatched++;
         mh.handleAccumulatedMovement();
      }
   }

   private static SDL_Event.Buffer peepBuffer() {
      SDL_Event.Buffer buf = peepBuffer;
      if (buf == null) {
         buf = SDL_Event.malloc(PEEP_BATCH);
         peepBuffer = buf;
      }
      return buf;
   }

   private static int windowIdFor(long handle) {
      if (handle != cachedWindowHandle) {
         cachedWindowHandle = handle;
         cachedWindowId = SDLVideo.SDL_GetWindowID(handle);
      }
      return cachedWindowId;
   }

   public static void resetForTest() {
      previewActive = false;
      previewPlayer = null;
      shadowPending = false;
      shadowVerifyActive = false;
      framesChecked = 0L;
      framesLatched = 0L;
      eventsLatched = 0L;
      guiFramesChecked = 0L;
      guiFramesLatched = 0L;
      guiEventsLatched = 0L;
      shadowChecks = 0L;
      shadowMismatches = 0L;
   }

   public static String line() {
      return String.format(Locale.ROOT, "Late-latch %s | %d/%d frames (%d ev, %d real-rotation picks) | gui %d/%d (%d ev) | shadow %d (mism %d)",
         enabled ? "on" : "off", framesLatched, framesChecked, eventsLatched, picksSuspended, guiFramesLatched, guiFramesChecked, guiEventsLatched,
         shadowChecks, shadowMismatches);
   }

   public static final String[] COUNTERS = {"framesChecked", "framesLatched", "eventsLatched", "guiFramesChecked", "guiFramesLatched",
      "guiEventsLatched", "shadowChecks", "shadowMismatches", "picksSuspended"};

   public static long[] counters() {
      return new long[] {framesChecked, framesLatched, eventsLatched, guiFramesChecked, guiFramesLatched, guiEventsLatched, shadowChecks,
         shadowMismatches, picksSuspended};
   }

   public static String toJson() {
      return "\"enabled\": " + enabled;
   }
}
