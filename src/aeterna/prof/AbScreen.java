package io.github.aeterna.prof;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.aeterna.Aeterna;
import io.github.aeterna.Tunables;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * /aeterna prof auto screen (T3, D104): a two-round screening chain kept in aeterna-ab-screen.json in the game dir.
 *  - round 1: every dropdown section of every Performance module is one group factor (AbFactors.Mode.SCREEN);
 *  - at its end, groups whose pooled frameUs |t| >= Tunables.abScreenT "moved" and are written as the next round;
 *  - round 2: only the moved groups' toggles, one factor each (AbFactors.Mode.ONLY); then the chain is done.
 * The same command continues the chain; "screen restart" starts at round 1. A crashed or stopped run changes no state.
 */
final class AbScreen {
   private AbScreen() {}

   static final String FILE = "aeterna-ab-screen.json";

   /** What the next /aeterna prof auto screen runs. */
   record Next(int round, Set<String> groups, String from) {}

   static Next next(Path dir) {
      Path p = dir.resolve(FILE);
      if (!Files.isRegularFile(p)) {
         return new Next(1, Set.of(), "");
      }
      try {
         JsonObject o = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
         int round = o.get("round").getAsInt();
         Set<String> moved = new LinkedHashSet<>();
         for (JsonElement e : o.getAsJsonArray("moved")) {
            moved.add(e.getAsString());
         }
         String from = o.has("file") ? o.get("file").getAsString() : "";
         // after round 1 with something moved: round 2 on those groups; otherwise (nothing moved, or round 2 done) start over
         return round == 1 && !moved.isEmpty() ? new Next(2, moved, from) : new Next(1, Set.of(), from);
      } catch (IOException | RuntimeException ex) {
         Aeterna.LOG.warn("[AB][SCREEN] unreadable {} ({}): starting at round 1", FILE, ex.toString());
         return new Next(1, Set.of(), "");
      }
   }

   static void restart(Path dir) throws IOException {
      Files.deleteIfExists(dir.resolve(FILE));
   }

   /**
    * Records a finished round (io thread). Round 1: the moved groups by |t| on pooled frameUs. Returns the chat summary line.
    */
   static String record(Path dir, int round, String abFile, AbFactors.Factor[] fs, List<AbAnalysis.Effect> frameEffects, int clusters) {
      double thr = Tunables.abScreenT;
      List<String> moved = new ArrayList<>();
      JsonArray groups = new JsonArray();
      for (AbAnalysis.Effect e : frameEffects) {
         AbFactors.Factor f = fs[e.factor()];
         boolean m = Double.isFinite(e.t()) && Math.abs(e.t()) >= thr;
         JsonObject g = new JsonObject();
         g.addProperty("key", f.key());
         g.addProperty("id", f.id());
         g.addProperty("settings", f.s().length);
         g.addProperty("effectUs", e.effect());
         g.addProperty("t", e.t());
         g.addProperty("moved", m);
         groups.add(g);
         Aeterna.LOG.info("[AB][SCREEN] round={} group={} settings={} effectUs={} t={} moved={} thr={}", round, f.key(), f.s().length,
            AbAnalysis.num(e.effect()), AbAnalysis.num(e.t()), m, thr);
         if (m && round == 1) {
            moved.add(f.key());
         }
      }
      JsonObject o = new JsonObject();
      o.addProperty("round", round);
      o.addProperty("file", abFile);
      o.addProperty("screenT", thr);
      o.addProperty("clusters", clusters);
      JsonArray mv = new JsonArray();
      moved.forEach(mv::add);
      o.add("moved", mv);
      o.add("factors", groups);
      try {
         Files.writeString(dir.resolve(FILE), o.toString(), StandardCharsets.UTF_8);
      } catch (IOException ex) {
         Aeterna.LOG.error("[AB][SCREEN] write failed {}", ex.toString());
         return "[Aeterna] Screening state not saved: " + ex;
      }
      if (round == 1) {
         return moved.isEmpty()
            ? String.format(Locale.ROOT, "[Aeterna] Screening round 1: no group moved frame time by |t| >= %.1f. Screening is done.", thr)
            : String.format(Locale.ROOT, "[Aeterna] Screening round 1: %d of %d groups moved (|t| >= %.1f). Run /aeterna prof auto screen again for round 2.",
               moved.size(), frameEffects.size(), thr);
      }
      return "[Aeterna] Screening round 2 done: every toggle of the moved groups measured on its own. The next screen starts over.";
   }
}
