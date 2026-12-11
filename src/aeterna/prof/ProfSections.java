package io.github.aeterna.prof;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Engine sections of /aeterna prof, each registered by its owner in one line: the summary object under {@code key}, an optional
 * session-start snapshot, and an optional per-second object for windows.jsonl under {@code windowKey}. A failing supplier writes
 * {"error": ...} in its place, never a broken dump. Re-registering a key replaces it. Dump order = registration order.
 * Replaced one hand-written field + start hook + JSON block per engine in AeternaProfiler (owner: tech-debt flag "prof registry").
 */
public final class ProfSections {
   public record Section(String key, Supplier<String> summary, @Nullable Runnable start, @Nullable String windowKey, @Nullable Supplier<String> window) {
   }

   private static final CopyOnWriteArrayList<Section> SECTIONS = new CopyOnWriteArrayList<>();
   // slf4j, not Aeterna.LOG: headless tests load this class without the engine
   private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Aeterna");

   private ProfSections() {
   }

   public static void register(String key, Supplier<String> summary, @Nullable Runnable start, @Nullable String windowKey,
      @Nullable Supplier<String> window) {
      Section s = new Section(key, summary, start, windowKey, window);
      for (int i = 0; i < SECTIONS.size(); i++) {
         if (SECTIONS.get(i).key().equals(key)) {
            SECTIONS.set(i, s);
            return;
         }
      }
      SECTIONS.add(s);
   }

   public static void register(String key, Supplier<String> summary, @Nullable Runnable start) {
      register(key, summary, start, null, null);
   }

   public static void register(String key, Supplier<String> summary) {
      register(key, summary, null, null, null);
   }

   /**
    * A section of counters that only grow (since launch): the dump shows each one for THIS session (minus its value at session
    * start) and since launch. Counters reported without the snapshot made a later dump carry every earlier session's totals.
    * {@code extra} = more fields for the object, without braces (or null).
    */
   public static void registerCounters(String key, String[] names, Supplier<long[]> values, @Nullable Supplier<String> extra) {
      long[] base = new long[names.length];
      register(key, () -> counterJson(names, values.get(), base, extra == null ? null : extra.get()), () -> {
         long[] v = values.get();
         System.arraycopy(v, 0, base, 0, Math.min(v.length, base.length));
      });
   }

   static String counterJson(String[] names, long[] now, long[] base, @Nullable String extra) {
      StringBuilder sb = new StringBuilder(64 + names.length * 48).append('{');
      if (extra != null && !extra.isEmpty()) {
         sb.append(extra).append(", ");
      }
      sb.append("\"session\": {");
      for (int i = 0; i < names.length; i++) {
         sb.append(i == 0 ? "" : ", ").append('"').append(names[i]).append("\": ").append(now[i] - base[i]);
      }
      sb.append("}, \"total\": {");
      for (int i = 0; i < names.length; i++) {
         sb.append(i == 0 ? "" : ", ").append('"').append(names[i]).append("\": ").append(now[i]);
      }
      return sb.append("}}").toString();
   }

   static int size() {
      return SECTIONS.size();
   }

   /** Session start: every section's snapshot (a failure is logged and skipped). */
   static void startAll() {
      for (Section s : SECTIONS) {
         Runnable r = s.start();
         if (r != null) {
            try {
               r.run();
            } catch (Throwable t) {
               LOG.warn("[Aeterna][Prof] {} start hook failed: {}", s.key(), t.toString());
            }
         }
      }
   }

   /** Summary: {@code   "key": {...},\n} per section. */
   static void appendSummaries(StringBuilder sb) {
      for (Section s : SECTIONS) {
         sb.append("  \"").append(s.key()).append("\": ").append(call(s.summary())).append(",\n");
      }
   }

   /** windows.jsonl: {@code ,"windowKey":{...}} per section that has a window object. */
   static String windowFragments() {
      StringBuilder sb = new StringBuilder(256);
      for (Section s : SECTIONS) {
         Supplier<String> w = s.window();
         if (w != null && s.windowKey() != null) {
            sb.append(",\"").append(s.windowKey()).append("\":").append(call(w));
         }
      }
      return sb.toString();
   }

   private static String call(Supplier<String> s) {
      try {
         return s.get();
      } catch (Throwable t) {
         return "{\"error\": \"" + t.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
      }
   }

   static void resetForTest() {
      SECTIONS.clear();
   }
}
