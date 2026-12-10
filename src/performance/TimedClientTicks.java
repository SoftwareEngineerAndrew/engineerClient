package com.engineerclient.performance;

import io.github.aeterna.prof.AeternaProfiler;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

// Fabric client tick callbacks bypass the event bus; wrapped at register so /aeterna prof names them (topModules, worstFrames slowTick).
public final class TimedClientTicks {
   private TimedClientTicks() {
   }

   public static Object wrap(Object listener) {
      if (listener instanceof ClientTickEvents.EndTick h) {
         Class<?> owner = owner(listener.getClass());
         return (ClientTickEvents.EndTick) mc -> {
            if (!AeternaProfiler.active) {
               h.onEndTick(mc);
               return;
            }
            long t = System.nanoTime();
            try {
               h.onEndTick(mc);
            } finally {
               AeternaProfiler.recordTickNs(owner, System.nanoTime() - t);
            }
         };
      }
      if (listener instanceof ClientTickEvents.StartTick h) {
         Class<?> owner = owner(listener.getClass());
         return (ClientTickEvents.StartTick) mc -> {
            if (!AeternaProfiler.active) {
               h.onStartTick(mc);
               return;
            }
            long t = System.nanoTime();
            try {
               h.onStartTick(mc);
            } finally {
               AeternaProfiler.recordTickNs(owner, System.nanoTime() - t);
            }
         };
      }
      return listener;
   }

   // Kotlin lambda classes (-Xlambdas=class) -> enclosing class; Java lambdas (hidden) -> nest host.
   static Class<?> owner(Class<?> c) {
      try {
         Class<?> o = c.isHidden() ? c.getNestHost() : c;
         while (o.getEnclosingClass() != null) {
            o = o.getEnclosingClass();
         }
         return o;
      } catch (Throwable t) {
         return c;
      }
   }
}
