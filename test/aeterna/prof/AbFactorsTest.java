package io.github.aeterna.prof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

// /aeterna prof auto policy against the source: every key the policy names exists, the classes do not overlap, the parent
// graph is a forest of randomized toggles, and every default-ON toggle of every Performance module is classified (a new perf
// toggle fails here until someone decides whether it is fast, slow or excluded, instead of being measured wrongly in game).
final class AbFactorsTest {
   private static final Pattern MODULE_NAME = Pattern.compile("name\\s*=\\s*\"([^\"]+)\"");
   private static final Pattern BOOL = Pattern.compile("BooleanSetting\\(\\s*\"([^\"]+)\"\\s*,\\s*([^,)]+)");

   /** module name -> source text, for every module declared in the Performance category */
   private static Map<String, String> performanceModules() throws IOException {
      Map<String, String> out = new LinkedHashMap<>();
      try (Stream<Path> files = Files.walk(Path.of("src"))) {
         for (Path p : (Iterable<Path>)files.filter(f -> f.toString().endsWith(".kt"))::iterator) {
            String src = Files.readString(p, StandardCharsets.UTF_8);
            int cat = src.indexOf("Category.custom(\"Performance\"");
            if (cat < 0) {
               continue;
            }
            int ctor = src.lastIndexOf(": Module(", cat);
            assertTrue(ctor >= 0, p + ": Performance category outside a Module constructor");
            Matcher m = MODULE_NAME.matcher(src);
            assertTrue(m.find(ctor), p + ": no module name");
            out.put(m.group(1), src);
         }
      }
      assertEquals(12, out.size(), "Performance modules found: " + out.keySet() + " (update this count when one is added or removed)");
      return out;
   }

   private static String moduleOf(String key) {
      return key.substring(0, key.indexOf('/'));
   }

   private static String settingOf(String key) {
      return key.substring(key.indexOf('/') + 1);
   }

   @Test
   void everyPolicyKeyNamesARealBooleanSettingOfItsModule() throws IOException {
      Map<String, String> mods = performanceModules();
      Set<String> keys = new HashSet<>();
      keys.addAll(AbFactors.EXCLUDED.keySet());
      keys.addAll(AbFactors.FAST);
      keys.addAll(AbFactors.SLOW);
      keys.addAll(AbFactors.MODULE_INDEPENDENT);
      keys.addAll(AbFactors.PARENT.keySet());
      keys.addAll(AbFactors.PARENT.values());
      keys.remove(AbFactors.OWNERS_KEY);
      List<String> missing = new ArrayList<>();
      for (String k : keys) {
         String src = mods.get(moduleOf(k));
         if (src == null || !src.contains("BooleanSetting(\"" + settingOf(k) + "\"")) {
            missing.add(k);
         }
      }
      assertTrue(missing.isEmpty(), "policy keys with no matching BooleanSetting: " + missing);
      assertTrue(mods.get(AbFactors.OWNERS_MODULE).contains("BooleanSetting(\"GPU ${o.label}\""), "owner group template moved");
      // the runtime check agrees with the source check on the same key set
      Set<String> existing = new HashSet<>(keys);
      assertTrue(AbFactors.staleKeys(existing, true).isEmpty(), AbFactors.staleKeys(existing, true).toString());
      Set<String> withoutOne = new HashSet<>(existing);
      withoutOne.remove("Render Engine/HUD Caching");
      assertTrue(AbFactors.staleKeys(withoutOne, true).contains("Render Engine/HUD Caching"), "a renamed setting is reported");
      assertTrue(AbFactors.staleKeys(existing, false).contains(AbFactors.OWNERS_KEY), "a missing owner group is reported");
   }

   @Test
   void classesDoNotOverlapAndParentsFormAForestOfRandomizedToggles() {
      for (String k : AbFactors.FAST) {
         assertFalse(AbFactors.SLOW.contains(k) || AbFactors.EXCLUDED.containsKey(k), k);
      }
      for (String k : AbFactors.SLOW) {
         assertFalse(AbFactors.EXCLUDED.containsKey(k), k);
      }
      for (Map.Entry<String, String> e : AbFactors.PARENT.entrySet()) {
         String child = e.getKey();
         String parent = e.getValue();
         assertTrue(child.equals(AbFactors.OWNERS_KEY) || AbFactors.FAST.contains(child) || AbFactors.SLOW.contains(child), "child not randomized: " + child);
         assertTrue(AbFactors.FAST.contains(parent) || AbFactors.SLOW.contains(parent), "parent not randomized: " + parent);
         assertEquals(moduleOf(parent), moduleOf(child), "parent links stay inside a module: " + child);
         Set<String> seen = new HashSet<>();
         for (String p = child; p != null; p = AbFactors.PARENT.get(p)) {
            assertTrue(seen.add(p), "parent cycle through " + p);
         }
      }
      for (String k : AbFactors.MODULE_INDEPENDENT) {
         assertTrue(AbFactors.FAST.contains(k) || AbFactors.SLOW.contains(k), k);
      }
   }

   @Test
   void everyDefaultOnPerformanceToggleIsClassified() throws IOException {
      List<String> unclassified = new ArrayList<>();
      int defaultOn = 0;
      for (Map.Entry<String, String> mod : performanceModules().entrySet()) {
         Matcher m = BOOL.matcher(mod.getValue());
         while (m.find()) {
            String name = m.group(1);
            String def = m.group(2).trim();
            if (name.equals("GPU ${o.label}") || def.equals("false")) {
               continue;
            }
            int eol = mod.getValue().indexOf('\n', m.end());
            if (mod.getValue().substring(m.end(), eol < 0 ? mod.getValue().length() : eol).contains(".hide()")) {
               continue;
            }
            defaultOn++;
            String k = AbFactors.key(mod.getKey(), name);
            if (!AbFactors.FAST.contains(k) && !AbFactors.SLOW.contains(k) && !AbFactors.EXCLUDED.containsKey(k)) {
               unclassified.add(k + " (default " + def + ")");
            }
         }
      }
      assertTrue(defaultOn > 100, "found " + defaultOn + " default-on toggles: the source pattern no longer matches");
      assertTrue(unclassified.isEmpty(), "default-on Performance toggles not in AbFactors FAST/SLOW/EXCLUDED: " + unclassified);
   }

   @Test
   void exclusionReasonsNameTheirClass() {
      for (Map.Entry<String, String> e : AbFactors.EXCLUDED.entrySet()) {
         String why = e.getValue();
         assertTrue(why.startsWith("EVENT_ONLY: ") || why.startsWith("UNSAFE: ") || why.startsWith("UI: ") || why.startsWith("DEBUG: "), e.getKey() + ": " + why);
      }
   }
}
