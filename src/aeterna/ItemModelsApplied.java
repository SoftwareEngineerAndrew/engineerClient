package io.github.aeterna;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one "new baked item models are live" event (PD13), fired from ModelManager.apply's TAIL (ModelManagerItemInputsMixin, the
 * only hook on it). The engine first drops every table keyed by a baked model's identity (inputs re-classified, GUI states,
 * captured roots: ItemRoots.generation moves, appearance kinds, head renderers, memo verdicts), then each listener gets the new
 * item model ids (Pack Disabler's unmapped table looks, Custom Textures' id set). A listener registered after a reload already
 * happened is handed that reload's ids at once, so its registration order against the first resource load can't matter.
 */
public final class ItemModelsApplied {
   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");
   private static final List<Listener> LISTENERS = new ArrayList<>();
   private static @Nullable Set<Identifier> last;
   public static long fired;
   public static long listenerFailures;

   private record Listener(String name, Consumer<Set<Identifier>> action) {
   }

   private ItemModelsApplied() {
   }

   public static synchronized void listen(String name, Consumer<Set<Identifier>> action) {
      Listener l = new Listener(name, action);
      LISTENERS.add(l);
      if (last != null) {
         run(l, last);
      }
   }

   /** ModelManagerItemInputsMixin, after the engine's own tables were dropped. */
   public static synchronized void fire(Set<Identifier> ids) {
      fired++;
      last = ids;
      for (int i = 0, n = LISTENERS.size(); i < n; i++) {
         run(LISTENERS.get(i), ids);
      }
      if (io.github.aeterna.Tunables.devLogging) {
         LOG.info("[AETERNA][ITEM_MODELS_APPLIED] n={} models={} listeners={} failures={}", fired, ids.size(), LISTENERS.size(), listenerFailures);
      }
   }

   private static void run(Listener l, Set<Identifier> ids) {
      try {
         l.action().accept(ids);
      } catch (RuntimeException e) {
         // never break a resource reload; the listener's own state stays as it was
         listenerFailures++;
         LOG.warn("[AETERNA][ITEM_MODELS_APPLIED] listener={} failed: {}", l.name(), e.toString());
      }
   }

   /** Tests only. */
   static synchronized void resetForTest() {
      LISTENERS.clear();
      last = null;
      fired = 0L;
      listenerFailures = 0L;
   }
}
