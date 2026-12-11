package io.github.aeterna.culling;

import io.github.aeterna.Aeterna;
import io.github.aeterna.Tunables;

// Entity visibility counters (/aeterna prof "visibility") and the shadow check (Entity Culling > Shadow Verify).
public final class VisWave {
   private VisWave() {
   }

   // Re-runs vanilla's EntityRenderDispatcher.shouldRender for every entity we hid and re-derives the culling box through the
   // renderer; mismatches are counted and logged ([VIS][SHADOW]). Debug only.
   public static boolean shadow = false;

   public static final int FRAMES = 0;
   public static final int ENTITIES = 1;
   public static final int SKIP_EC_HIDE = 2;
   public static final int SKIP_INVISIBLE_STAND = 3;
   public static final int SKIP_ROOM = 4;
   public static final int SKIP_FRUSTUM = 5;
   public static final int SKIP_SODIUM = 6;
   public static final int SKIP_DISTANCE = 7;
   public static final int SKIP_RAYS = 8;
   public static final int SKIP_CELL = 9;
   public static final int SKIP_SECTION = 10;
   public static final int RESIDENT_DRAWN = 11;
   public static final int UND_RENDERER = 12;
   public static final int UND_BOX = 13;
   public static final int UND_LEASH = 14;
   public static final int UND_CAMERA = 15;
   public static final int VISIBLE = 16;
   public static final int RAY_ENTITIES = 17;
   public static final int RAYS_CAST = 18;
   public static final int RAY_VISIBLE_REUSE = 19;
   public static final int RAY_BUDGET_VISIBLE = 20;
   public static final int RAY_UNMESHED_SECTIONS = 21;
   public static final int GRACE_VISIBLE = 22;
   public static final int SODIUM_QUERIES = 23;
   public static final int CELLS_TESTED = 24;
   public static final int CELLS_FRUSTUM_CULLED = 25;
   public static final int SHADOW_CHECKS = 26;
   public static final int SHADOW_MISMATCH = 27;
   public static final int BOX_CHECKS = 28;
   public static final int BOX_MISMATCH = 29;
   public static final int STAR_MISMATCH = 30;
   public static final int EC_HIDE_EVALS = 31;
   public static final int TAG_KEPT_OCCLUDED = 32;
   public static final int ROOM_KEPT = 33;
   // EC hide rules not run: the entity was off view on a frame its cached answer had expired
   public static final int HIDE_DEFERRED = 34;
   // off view decided by the superset prefilter (no renderer, box or equipment reads); shadow re-runs the exact test
   public static final int PREFILTER_SKIP = 35;
   public static final int PREFILTER_CHECKS = 36;
   public static final int PREFILTER_MISMATCH = 37;
   // LevelExtractor's isEntityVisible skipped for a stamped survivor; shadow re-runs vanilla's test for it
   public static final int STAMP_SKIPS = 38;
   public static final int STAMP_CHECKS = 39;
   public static final int STAMP_MISMATCH = 40;
   public static final int COUNT = 41;
   public static final String[] NAMES = {
      "frames", "entities", "skipEcHide", "skipInvisibleStand", "skipRoom", "skipFrustum", "skipSodium", "skipDistance",
      "skipRays", "skipCell", "skipSectionUnbuilt", "residentDrawn", "undRendererOverride", "undUnknownBox", "undLeash", "undCamera",
      "visible", "rayEntities", "raysCast", "rayVisibleReuse", "rayBudgetVisible", "rayUnmeshedSections", "graceVisible",
      "sodiumQueries", "cellsTested", "cellsFrustumCulled", "shadowChecks", "shadowMismatch", "boxChecks", "boxMismatch",
      "starMismatch", "ecHideEvals", "tagKeptOccluded", "roomKept", "hideDeferred", "prefilterSkip",
      "prefilterChecks", "prefilterMismatch", "stampSkips", "stampChecks", "stampMismatch",
   };
   public static final long[] C = new long[COUNT];
   private static final long[] PROF_START = new long[COUNT];

   private static int logsThisWorld;

   public static void inc(int i) {
      C[i]++;
   }

   public static void countResult(int r) {
      switch (r) {
         case EntityCullPredicate.VISIBLE -> C[VISIBLE]++;
         case EntityCullPredicate.HIDDEN_DISTANCE -> C[SKIP_DISTANCE]++;
         case EntityCullPredicate.HIDDEN_FRUSTUM -> C[SKIP_FRUSTUM]++;
         case EntityCullPredicate.HIDDEN_SODIUM -> C[SKIP_SODIUM]++;
         case EntityCullPredicate.HIDDEN_SECTION -> C[SKIP_SECTION]++;
         case EntityCullPredicate.UND_RENDERER, EntityCullPredicate.UND_NO_RENDERER -> C[UND_RENDERER]++;
         case EntityCullPredicate.UND_BOX -> C[UND_BOX]++;
         case EntityCullPredicate.UND_LEASH -> C[UND_LEASH]++;
         case EntityCullPredicate.UND_CAMERA -> C[UND_CAMERA]++;
         default -> {
         }
      }
   }

   public static void log(String event, String kv) {
      if (logsThisWorld++ < Tunables.visLogBudget) {
         Aeterna.LOG.warn("[VIS][{}] {}", event, kv);
      }
   }

   public static void onWorldReset() {
      logsThisWorld = 0;
   }

   public static void profStart() {
      System.arraycopy(C, 0, PROF_START, 0, COUNT);
   }

   public static String profJson() {
      StringBuilder sb = new StringBuilder(1024).append("{\"shadow\": ").append(shadow).append(", \"wallRays\": ").append(Aeterna.wallRayCulling)
         // renderer-class profile lookups since launch: one per renderer instance, flat once warm (each was a ClassValue slow path per call)
         .append(", \"cullProfileLookupsTotal\": ").append(EntityCullPredicate.profileLookups)
         .append(", \"stampGate\": \"").append(VisibleStampGate.line().replace("\"", "'")).append('"');
      for (int i = 0; i < COUNT; i++) {
         sb.append(", \"").append(NAMES[i]).append("\": ").append(C[i] - PROF_START[i]);
      }
      return sb.append('}').toString();
   }
}
