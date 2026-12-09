package io.github.aeterna.prof;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Discrete, rare events during a /aeterna prof session (renderer reloads, level swaps, render-distance packets, swapchain
 * reconfigures, warm-pool evictions), stamped with the frame index so worst frames can be joined to their cause.
 * Allocates per event (events are rare); every one is also logged as a [AeternaProf/EVENT] line.
 */
public final class ProfEvents {
   public static final int MAX_EVENTS = 4000;
   private static final int STACK_DEPTH = 18;
   private static final StackWalker WALKER = StackWalker.getInstance();

   public record Event(long frame, double tMs, String type, String detail, String stack) {
   }

   private static final List<Event> EVENTS = new ArrayList<>(256);
   private static int dropped;

   private ProfEvents() {
   }

   static void reset() {
      EVENTS.clear();
      dropped = 0;
   }

   public static void record(String type, String detail, boolean withStack) {
      if (!AeternaProfiler.active) {
         return;
      }
      String stack = withStack ? stack() : "";
      Event e = new Event(AeternaProfiler.currentFrameIndex(), AeternaProfiler.sessionMs(), type, detail, stack);
      if (EVENTS.size() < MAX_EVENTS) {
         EVENTS.add(e);
      } else {
         dropped++;
      }
      io.github.aeterna.Aeterna.LOG.info(
         "[AeternaProf/EVENT] frame={} t={}ms type={} {}{}", e.frame(), String.format(Locale.ROOT, "%.1f", e.tMs()), type, detail,
         withStack ? " stack=" + stack : ""
      );
   }

   private static String stack() {
      // skip this class + the mixin handler frame; keep the caller chain that triggered the event
      return WALKER.walk(s -> s.skip(2)
         .limit(STACK_DEPTH)
         .map(f -> simpleClass(f.getClassName()) + "." + f.getMethodName() + ":" + f.getLineNumber())
         .collect(Collectors.joining(" < ")));
   }

   private static String simpleClass(String name) {
      int dot = name.lastIndexOf('.');
      return dot < 0 ? name : name.substring(dot + 1);
   }

   // Events in [frame - before, frame + after], for joining into a worst-frame entry.
   static List<Event> near(long frame, long before, long after) {
      List<Event> out = new ArrayList<>(2);
      for (int i = 0, n = EVENTS.size(); i < n; i++) {
         Event e = EVENTS.get(i);
         if (e.frame() >= frame - before && e.frame() <= frame + after) {
            out.add(e);
         }
      }
      return out;
   }

   static List<Event> all() {
      return EVENTS;
   }

   static int dropped() {
      return dropped;
   }
}
