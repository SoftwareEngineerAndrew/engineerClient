package io.github.aeterna.prof;

import com.adm.clickgui.settings.Setting;
import com.adm.clickgui.settings.impl.BooleanSetting;
import com.adm.features.Module;
import com.adm.features.ModuleManager;
import com.engineerclient.render.overlay.WorldOverlays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which settings /aeterna prof auto randomizes, and how. Keys are "Module Name/Setting Name" exactly as registered.
 * Policy (the run validates the shipped defaults; default-off toggles are not shipped behaviour and some change visuals):
 *  - a factor is a plain BooleanSetting of a Performance-category module that is default ON, not hidden, in an enabled module
 *    (MODULE_INDEPENDENT excepted), not EXCLUDED, and not made inert by an ancestor held OFF;
 *  - SLOW factors change state only every Tunables.abSlowHoldMs and pay Tunables.abSlowSettleMs after a flip (their switch has
 *    a transient longer than a block: cache rebuilds, visibility graphs; or an arm whose cost recurs on a period longer than a block);
 *  - PARENT: a child only acts while its parent is on. The analysis codes it nested (on AND every ancestor on) and fits a
 *    "leak" column (on while an ancestor is off) whose effect must be zero: a non-zero leak means the parent link is wrong;
 *  - World Overlays' 37 "GPU <feature>" toggles are one factor (OWNERS_KEY), forced together.
 * A default-ON setting in no list is still randomized every block but flagged unclassified ([AB][UNCLASSIFIED], HUD, ab.json).
 * Every key in every list must resolve or the run does not start (a renamed setting would otherwise be measured wrongly).
 */
final class AbFactors {
   private AbFactors() {}

   static final String PERFORMANCE_CATEGORY = "Performance";
   static final String OWNERS_MODULE = "World Overlays";
   static final String OWNERS_KEY = "World Overlays/GPU <every feature>";

   /** One randomized unit: one setting, or (owner group) every setting in s forced together. ancestors index the factor array. */
   record Factor(String id, String key, String module, String setting, BooleanSetting[] s, boolean def, boolean raw, boolean slow, int[] ancestors,
      boolean classified) {}

   record Skipped(String module, String setting, String reason) {}

   /** stale non-empty: the policy names settings that do not exist (factors is then empty). */
   record Resolved(List<Factor> factors, List<Skipped> skipped, List<String> stale) {}

   static final Map<String, String> EXCLUDED = new LinkedHashMap<>();
   static final Set<String> FAST = new LinkedHashSet<>();
   static final Set<String> SLOW = new LinkedHashSet<>();
   /** child -> direct parent */
   static final Map<String, String> PARENT = new LinkedHashMap<>();
   /** settings that act with their own module off (another module uses the engine they configure) */
   static final Set<String> MODULE_INDEPENDENT = new LinkedHashSet<>();

   private static final String RE = "Render Engine";
   private static final String CBE = "Chunk Build Engine";
   private static final String CC = "Chunk Culling";
   private static final String EC = "Entity Culling";
   private static final String EE = "Entity Engine";
   private static final String HE = "Hook Engine";
   private static final String INT = "Item & Name Tag Engine";
   private static final String PC = "Particle Culling";
   private static final String PERF = "Performance";
   private static final String TD = "Terrain Draw";
   private static final String TE = "Tick Engine";
   private static final String WO = "World Overlays";

   static {
      String event = "EVENT_ONLY: acts at %s, not per frame; a block never sees it";
      exclude(RE, "Fast World Swaps", String.format(event, "world swaps"));
      exclude(RE, "High Priority Network Thread", String.format(event, "connection setup (thread start)"));
      exclude(RE, "Batch Item Atlas", String.format(event, "resource reloads"));
      exclude(RE, "Presize Item Atlas", String.format(event, "resource reloads"));
      exclude(RE, "Free HUD Memory When Off", String.format(event, "HUD Caching / Render Engine being turned off"));
      exclude(RE, "Tooltip Contributor Versions", String.format(event, "Party Finder / price data arrival for cached tooltips"));
      exclude(CBE, "Keep Renderer Buffers", String.format(event, "world swaps"));
      exclude(EE, "Bake Meshes At Load", String.format(event, "resource load"));
      exclude(HE, "Free Room Pieces Each Run", String.format(event, "dungeon run boundaries"));
      exclude(HE, "Adopt In-Flight Room Decodes", String.format(event, "dungeon run boundaries"));
      exclude(HE, "Carry Room Pieces To Next Run", String.format(event, "dungeon run boundaries"));
      exclude(TE, "Chat Keyword Dispatch", String.format(event, "chat lines (a few per second at most)"));
      exclude(TE, "Reuse Chat Scratch", String.format(event, "chat lines (a few per second at most)"));
      exclude(TE, "Chat Line Content Check", String.format(event, "chat lines (a few per second at most)"));
      exclude(RE, "Lean HUD Memory", "UNSAFE: changes the saved HUD image layout (depth buffer), so every flip reallocates every HUD texture");
      String ui = "UI: a visible feature or visual-fidelity choice, not a performance path; flipping it changes what the player sees";
      for (String s : new String[]{"Starred Mobs", "Pixel-Exact HUD Blit", "Hidden Slot Decorations", "Instant Menu Cursor", "Skip Menu Blur"}) {
         exclude(RE, s, ui);
      }
      exclude(CC, "Broken Walls", ui);
      for (String s : new String[]{"Keep Starred Mobs", "Keep Teammates", "Keep Highlighted"}) {
         exclude(EC, s, ui);
      }
      exclude(PC, "Keep Nearby", ui);
      for (String s : new String[]{"Show FPS", "Show 1% Low", "Show 0.1% Low", "Show TPS", "Show Ping"}) {
         exclude(PERF, s, ui);
      }
      String debug = "DEBUG: a verifier or timer, not a performance path (its own cost would be measured as an effect)";
      exclude(RE, "Verifier Fresh States", debug);
      exclude(RE, "Prof JFR", debug);
      exclude(RE, "Prof Spike Stacks", debug);
      exclude(RE, "Swing Trace Log", debug);
      exclude(TD, "GPU Timing", debug);
      // default ON only in the Devgineer jar
      exclude(TE, "ADR Shadow Verify", debug);
      exclude(TE, "Gate Drift Check", debug);
      exclude(WO, "Debug Checks", debug);

      slow(RE, "HUD Caching");
      slow(RE, "Tiled HUD Blit");
      slow(EE, "Instanced Entity Models");
      slow(INT, "Retained Name Tags");
      slow(INT, "Retained Items");
      slow(INT, "Retained Enchant Glint");
      slow(WO, "GPU Overlays");
      slow(TD, "One Call Per Layer");
      // its off arm re-reads doorways on timers of 1 s (walls) and 10 s (doors): a 500 ms block can't average that cost. (Chunk
      // Culling's settings now apply on the harness's SubscribeWhile.changed(), no longer on a once-a-second sync.)
      slow(CC, "Event-Driven Doorways");

      fast(CBE, "Pre-Mesh Dungeon", "Idle Pre-Mesh Lane", "Late Latch", "Stale Graph Fallback");
      // the solve key holds both: a flip re-solves on the next frame (the PVS table is built once per session, not per flip)
      fast(CC, "Hide Closed Doors", "Sightline Culling", "Exact View", "Room PVS");
      fast(EC, "Hide Rules Per Tick", "Hide Unseen Rooms", "Skip Off-Screen");
      fast(EE, "Exact Submission Order", "Instanced Blended Parts", "Multi-Draw Indirect", "Pose-Only Refresh");
      fast(HE, "HUD Clamp Without Moving", "Lazy Particle Cull", "Nametag Rays Only When Read", "Reuse Hot Events", "Skip Unheard Events",
         "Skip Unwanted Packet Events", "Sound Gain Only When Boosted", "Zoom Idle Skip");
      fast(INT, "Grouped Tag Order", "Direct Hologram Tags", "Hologram Light On Change", "Item Model Memo", "Item Quad Cache LRU", "Recheck Denied Holograms");
      fast(PC, "Hide Room Particles");
      fast(RE, "Animated HUD Parts", "Background Command Checks", "Head Skin Memo", "Atlas Sweep Skip", "Skin Lookup Resolve", "Cull Head Memo", "First Person Avatar", "Sign Filter Memo", "Invisible Check First", "Sign Empty Memo", "Hand Stack Memo", "Armor Layer Memo", "Block Entity List Cache", "Cached Tab List", "Cached Tooltips", "Camera Overlay Plan", "Entity Appearance Cache",
         "Epoch HUD Keys", "Event Overlay Activity", "GUI Item Cache", "Hide Changed Skulls At Once", "Hotbar Versioning", "Instant Block Updates", "Instant Death Tilt", "Instant Item Name", "Instant Perspective Toggle", "Instant Swing",
         "Item Model Inputs", "Live Animated HUD Parts", "Live Glint Hotbar Slots", "Mouse Late-Latch", "Packet-Fresh HUD Hashes", "Per-Frame HUD Keys", "Per-Frame Mod HUDs",
         "Per-Provider Slot Plans", "Planned Slot Highlights", "Replay Glint Items", "Replay Through Idle Animation", "Replay Unchanged Entities",
         "Reuse Entity States", "Reuse Display States", "Route Replay By Cost", "Same-Tick Camera Height", "Skip Empty Mod HUD Layer", "Skip Unchanged Redraws", "Partial HUD Redraw", "Split Busy HUD Parts", "Vignette Tick Cache",
         "Warm Pool Peak Retention", "Zero-Alloc HUD Frame");
      fast(TD, "Draw From Sodium's Buffer");
      fast(TE, "ADR Changed-Only Diff", "ADR HUD On Change", "Entity Index", "Event Gates", "Frame Box Pool", "Map Prediction Events", "Mimic Chest Events",
         "Positional Live Checks", "Positional-Only Refresh", "Secret Ping Events", "Secret Waypoints Events", "Splits Bests On Change", "Splits Bus Gate");
      fast(WO, "GPU Tracers", "Instanced Mob Boxes", "Persistent Frame Rings", "Pooled See-Through Submits", "See-Through Labels Pass",
         "Sorted Translucent Boxes");

      children(RE, "HUD Caching", "Hotbar Versioning", "Skip Empty Mod HUD Layer", "Cached Tab List", "Zero-Alloc HUD Frame", "Camera Overlay Plan",
         "Vignette Tick Cache", "Skip Unchanged Redraws", "Split Busy HUD Parts", "Tiled HUD Blit", "Per-Frame HUD Keys", "Per-Frame Mod HUDs",
         "Animated HUD Parts", "Live Animated HUD Parts");
      children(RE, "Per-Frame HUD Keys", "Epoch HUD Keys");
      children(RE, "Hotbar Versioning", "Live Glint Hotbar Slots");
      children(RE, "Reuse Entity States", "Entity Appearance Cache", "Replay Unchanged Entities", "Reuse Display States");
      // RenderStateCache.replayGate returns before gateCompare (the only submitStaticKey read) when replay is off
      children(RE, "Replay Unchanged Entities", "Route Replay By Cost", "Replay Through Idle Animation");
      children(RE, "GUI Item Cache", "Item Model Inputs");
      children(EE, "Instanced Entity Models", "Instanced Blended Parts", "Exact Submission Order", "Multi-Draw Indirect");
      children(INT, "Retained Items", "Retained Enchant Glint");
      children(INT, "Retained Name Tags", "Direct Hologram Tags", "Grouped Tag Order");
      children(WO, "GPU Overlays", "Instanced Mob Boxes", "GPU Tracers", "Persistent Frame Rings", "Sorted Translucent Boxes");
      PARENT.put(OWNERS_KEY, key(WO, "GPU Overlays"));
      children(TD, "One Call Per Layer", "Draw From Sodium's Buffer");
      children(CBE, "Pre-Mesh Dungeon", "Idle Pre-Mesh Lane");
      children(TE, "Event Gates", "Positional Live Checks", "Positional-Only Refresh");

      // ChunkCulling syncs these into DungeonCullEngine with the module off: Entity/Particle Culling use that engine
      MODULE_INDEPENDENT.add(key(CC, "Event-Driven Doorways"));
      MODULE_INDEPENDENT.add(key(CC, "Exact View"));
      MODULE_INDEPENDENT.add(key(CC, "Room PVS"));
   }

   private static void exclude(String module, String setting, String reason) {
      EXCLUDED.put(key(module, setting), reason);
   }

   private static void slow(String module, String setting) {
      SLOW.add(key(module, setting));
   }

   private static void fast(String module, String... settings) {
      for (String s : settings) {
         FAST.add(key(module, s));
      }
   }

   private static void children(String module, String parent, String... kids) {
      for (String k : kids) {
         PARENT.put(key(module, k), key(module, parent));
      }
   }

   static String key(String module, String setting) {
      return module + "/" + setting;
   }

   static String slug(String module, String setting) {
      StringBuilder sb = new StringBuilder(module.length() + setting.length() + 1);
      appendSlug(sb, module);
      sb.append('/');
      appendSlug(sb, setting);
      return sb.toString();
   }

   private static void appendSlug(StringBuilder sb, String s) {
      boolean sep = false;
      for (int i = 0; i < s.length(); i++) {
         char c = Character.toLowerCase(s.charAt(i));
         boolean alnum = c >= 'a' && c <= 'z' || c >= '0' && c <= '9';
         if (alnum) {
            if (sep && sb.length() > 0 && sb.charAt(sb.length() - 1) != '/') {
               sb.append('_');
            }
            sb.append(c);
            sep = false;
         } else {
            sep = true;
         }
      }
   }

   /** Every policy key (all lists, both sides of PARENT) that names no Performance boolean; OWNERS_KEY resolves when the group exists. */
   static List<String> staleKeys(Set<String> existing, boolean ownersExist) {
      Set<String> all = new LinkedHashSet<>();
      all.addAll(EXCLUDED.keySet());
      all.addAll(FAST);
      all.addAll(SLOW);
      all.addAll(MODULE_INDEPENDENT);
      all.addAll(PARENT.keySet());
      all.addAll(PARENT.values());
      List<String> out = new ArrayList<>();
      for (String k : all) {
         if (k.equals(OWNERS_KEY) ? !ownersExist : !existing.contains(k)) {
            out.add(k);
         }
      }
      // a key in two classes is a policy error too: the class decides how it is randomized
      for (String k : FAST) {
         if (SLOW.contains(k) || EXCLUDED.containsKey(k)) {
            out.add(k + " (in more than one class)");
         }
      }
      for (String k : SLOW) {
         if (EXCLUDED.containsKey(k)) {
            out.add(k + " (in more than one class)");
         }
      }
      return out;
   }

   private record Cand(String key, String module, String setting, BooleanSetting[] s, boolean def, boolean raw) {}

   /** Resolves the live factor list (settings are read on the render thread with no override active). */
   static Resolved resolve() {
      Map<String, BooleanSetting> byKey = new LinkedHashMap<>();
      Map<String, Module> moduleOf = new HashMap<>();
      Set<BooleanSetting> owners = Collections.newSetFromMap(new IdentityHashMap<>());
      owners.addAll(WorldOverlays.INSTANCE.getOwnerSettings());
      for (Module m : ModuleManager.INSTANCE.getModules().values()) {
         if (!PERFORMANCE_CATEGORY.equals(m.getCategory().getName())) {
            continue;
         }
         for (Setting<?> s : m.getSettings().values()) {
            if (s instanceof BooleanSetting b) {
               String k = key(m.getName(), s.getName());
               byKey.put(k, b);
               moduleOf.put(k, m);
            }
         }
      }
      List<Skipped> skipped = new ArrayList<>();
      List<String> stale = staleKeys(byKey.keySet(), !owners.isEmpty());
      if (!stale.isEmpty()) {
         return new Resolved(List.of(), skipped, stale);
      }

      Map<String, Cand> cands = new LinkedHashMap<>();
      Module ownersModule = null;
      for (Map.Entry<String, BooleanSetting> e : byKey.entrySet()) {
         String k = e.getKey();
         BooleanSetting b = e.getValue();
         Module m = moduleOf.get(k);
         if (owners.contains(b)) {
            ownersModule = m;
            continue;
         }
         String why = skipReason(k, b, m);
         if (why != null) {
            skipped.add(new Skipped(m.getName(), b.getName(), why));
            continue;
         }
         cands.put(k, new Cand(k, m.getName(), b.getName(), new BooleanSetting[]{b}, true, b.raw));
      }
      if (!owners.isEmpty()) {
         String why = null;
         boolean raw = true;
         for (BooleanSetting b : owners) {
            String w = skipReason(OWNERS_KEY, b, ownersModule);
            if (w != null && why == null) {
               why = w + " (" + b.getName() + ")";
            }
            raw &= b.raw;
         }
         if (why != null) {
            skipped.add(new Skipped(OWNERS_MODULE, "GPU <every feature>", why));
         } else {
            List<BooleanSetting> ordered = WorldOverlays.INSTANCE.getOwnerSettings();
            cands.put(OWNERS_KEY, new Cand(OWNERS_KEY, OWNERS_MODULE, "GPU <every feature> (" + ordered.size() + ")", ordered.toArray(new BooleanSetting[0]),
               true, raw));
         }
      }

      // inert: an ancestor that is not randomized is held off for the whole run
      List<String> order = new ArrayList<>();
      for (Cand c : cands.values()) {
         String held = heldOffAncestor(c.key(), cands, byKey, moduleOf);
         if (held != null) {
            skipped.add(new Skipped(c.module(), c.setting(), "INERT: ancestor " + held + " is off and not randomized"));
         } else {
            order.add(c.key());
         }
      }
      Map<String, Integer> index = new HashMap<>();
      for (int i = 0; i < order.size(); i++) {
         index.put(order.get(i), i);
      }
      List<Factor> out = new ArrayList<>(order.size());
      for (String k : order) {
         Cand c = cands.get(k);
         List<Integer> anc = new ArrayList<>();
         for (String p = PARENT.get(k); p != null; p = PARENT.get(p)) {
            Integer pi = index.get(p);
            if (pi != null) {
               anc.add(pi);
            }
         }
         int[] ancestors = new int[anc.size()];
         for (int i = 0; i < ancestors.length; i++) {
            ancestors[i] = anc.get(i);
         }
         String id = k.equals(OWNERS_KEY) ? "world_overlays/gpu_every_feature" : slug(c.module(), c.setting());
         boolean slow = SLOW.contains(k);
         boolean classified = slow || FAST.contains(k) || k.equals(OWNERS_KEY);
         out.add(new Factor(id, k, c.module(), c.setting(), c.s(), c.def(), c.raw(), slow, ancestors, classified));
      }
      return new Resolved(out, skipped, List.of());
   }

   private static String skipReason(String k, BooleanSetting b, Module m) {
      if (b.getClass() != BooleanSetting.class) {
         // subclasses (e.g. PhaseSetting) redefine value with their own side effects; the override would not reach them
         return "SUBCLASS: " + b.getClass().getSimpleName();
      }
      String why = EXCLUDED.get(k);
      if (why != null) {
         return why;
      }
      if (b.getHidden()) {
         return "HIDDEN: internal setting, not shown in the GUI";
      }
      if (!Boolean.TRUE.equals(b.getDefault())) {
         return "DEFAULT_OFF: not shipped behaviour (the run validates the defaults)";
      }
      if (m != null && !m.getEnabled() && !MODULE_INDEPENDENT.contains(k)) {
         return "MODULE_OFF: " + m.getName() + " is off, so the setting does nothing";
      }
      return null;
   }

   // first ancestor (walking up) that will not be randomized and is effectively off for the run, or null
   private static String heldOffAncestor(String k, Map<String, Cand> cands, Map<String, BooleanSetting> byKey, Map<String, Module> moduleOf) {
      for (String p = PARENT.get(k); p != null; p = PARENT.get(p)) {
         if (cands.containsKey(p)) {
            continue;
         }
         BooleanSetting b = byKey.get(p);
         Module m = moduleOf.get(p);
         boolean on = b != null && b.raw && (m == null || m.getEnabled() || MODULE_INDEPENDENT.contains(p));
         if (!on) {
            return p;
         }
      }
      return null;
   }

   /** Every BooleanSetting of every module still carrying an A/B override (must be none outside a run). */
   static int clearLeakedOverrides(List<String> leaked) {
      int n = 0;
      for (Module m : ModuleManager.INSTANCE.getModules().values()) {
         for (Setting<?> s : m.getSettings().values()) {
            if (s instanceof BooleanSetting b && b.abOverride != BooleanSetting.AB_NONE) {
               b.abOverride = BooleanSetting.AB_NONE;
               leaked.add(key(m.getName(), s.getName()));
               n++;
            }
         }
      }
      return n;
   }
}
