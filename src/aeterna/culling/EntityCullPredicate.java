package io.github.aeterna.culling;

import io.github.aeterna.Aeterna;
import io.github.aeterna.FastRendererAccess;
import io.github.aeterna.ModCompat;
import io.github.aeterna.RendererCacheHolder;
import io.github.aeterna.mixin.EntityRendererInvoker;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.AbstractMinecartRenderer;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.HappyGhastRenderer;
import net.minecraft.client.renderer.entity.IllusionerRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.SnifferRenderer;
import net.minecraft.client.renderer.entity.ThrownTridentRenderer;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

// The one vanilla 26.3 + Sodium 0.9.4 entity visibility answer every skip asks (prefilter, retained cells, rigid instances,
// holograms, room cull). Per entity per frame vanilla + Sodium do:
//   visible = (sodiumIsEntityVisible && vanillaShouldRender) || player is an indirect passenger; then the section must be built.
//   sodiumIsEntityVisible: useEntityCulling off -> true; glowing or shouldShowName -> true; culling box volume > 204800 -> true;
//     else the section-graph test of the culling box.
//   vanillaShouldRender: distance; !affectedByCulling -> true; frustum on getBoundingBoxForCulling(pt).inflate(0.5) (NaN or
//     zero size -> +-2 around the position); leash holder extension.
// Renderers whose culling box override we don't replicate, and those overriding shouldRender, are left to vanilla (UND_*).
// Nothing here is cached across frames.
public final class EntityCullPredicate {
   private EntityCullPredicate() {
   }

   public static final int VISIBLE = 0;
   public static final int HIDDEN_DISTANCE = 1;
   public static final int HIDDEN_FRUSTUM = 2;
   public static final int HIDDEN_SODIUM = 3;
   // Vanilla decides (never skipped by us): renderer overrides shouldRender, unknown culling-box override, leashed and
   // outside the frustum, camera/local player, no renderer.
   public static final int UND_RENDERER = 4;
   public static final int UND_BOX = 5;
   public static final int UND_LEASH = 6;
   public static final int UND_CAMERA = 7;
   public static final int UND_NO_RENDERER = 8;
   // LevelExtractor: the entity's render section is not compiled yet (Sodium: isSectionReady), outside build height exempt.
   public static final int HIDDEN_SECTION = 9;

   public static boolean isHidden(int r) {
      return r == HIDDEN_DISTANCE || r == HIDDEN_FRUSTUM || r == HIDDEN_SODIUM || r == HIDDEN_SECTION;
   }

   // the only reasons a keep-name-tag mode may override
   public static boolean isOcclusionHidden(int r) {
      return r == HIDDEN_SODIUM || r == HIDDEN_SECTION;
   }

   public static boolean isUndecided(int r) {
      return r >= UND_RENDERER && r <= UND_NO_RENDERER;
   }

   // Sodium 0.9.4 SodiumWorldRenderer.isEntityVisible: boxes above this volume are never section-culled (its ldc; pinned).
   public static final double SODIUM_MAX_CULL_VOLUME = 204800.0;
   // EntityRenderer.shouldRender: frustum box = culling box inflated by this; NaN box -> +-this around the position (pinned).
   public static final double VANILLA_FRUSTUM_INFLATE = 0.5;
   public static final double VANILLA_NAN_BOX_HALF = 2.0;

   // Sodium isEntityVisible steps 1-3; the section test runs only when this is true
   public static boolean sodiumMayCull(boolean sodiumEntityCulling, boolean appearsGlowing, boolean showsName, double cullBoxVolume) {
      if (!sodiumEntityCulling) {
         return false;
      }
      if (appearsGlowing || showsName) {
         return false;
      }
      return !(cullBoxVolume > SODIUM_MAX_CULL_VOLUME);
   }

   // ----- renderer culling-box profiles (derived once per renderer class by reflection) -----
   static final int BOX_BASE = 0;
   static final int BOX_LIVING = 1;
   static final int BOX_ILLUSIONER = 2;
   static final int BOX_SNIFFER = 3;
   static final int BOX_HAPPY_GHAST = 4;
   static final int BOX_TRIDENT = 5;
   static final int BOX_MINECART = 6;
   static final int BOX_UNKNOWN = 7;

   static final class Profile {
      final int box;
      final boolean overridesShouldRender;
      final boolean overridesAffectedByCulling;
      final String declaring;

      Profile(int box, boolean overridesShouldRender, boolean overridesAffectedByCulling, String declaring) {
         this.box = box;
         this.overridesShouldRender = overridesShouldRender;
         this.overridesAffectedByCulling = overridesAffectedByCulling;
         this.declaring = declaring;
      }
   }

   private static final ClassValue<Profile> PROFILES = new ClassValue<>() {
      @Override
      protected Profile computeValue(Class<?> type) {
         return profileOf(type);
      }
   };

   public static long profileLookups;

   // the renderer's own copy (CullProfileHolder) after the first lookup: the class value is computed once per renderer class
   static Profile profileFor(EntityRenderer<?, ?> r) {
      if (r instanceof CullProfileHolder h) {
         Object cached = h.aeterna$cullProfile();
         if (cached != null) {
            return (Profile)cached;
         }
         Profile p = PROFILES.get(r.getClass());
         profileLookups++;
         h.aeterna$setCullProfile(p);
         return p;
      }
      profileLookups++;
      return PROFILES.get(r.getClass());
   }

   static @Nullable Class<?> declaringClass(Class<?> type, String name, Class<?>... params) {
      for (Class<?> c = type; c != null; c = c.getSuperclass()) {
         try {
            c.getDeclaredMethod(name, params);
            return c;
         } catch (NoSuchMethodException ignored) {
         }
      }
      return null;
   }

   static int boxKindOf(@Nullable Class<?> declaring) {
      if (declaring == EntityRenderer.class || declaring == DisplayRenderer.class) {
         return BOX_BASE;
      }
      if (declaring == LivingEntityRenderer.class) {
         return BOX_LIVING;
      }
      if (declaring == IllusionerRenderer.class) {
         return BOX_ILLUSIONER;
      }
      if (declaring == SnifferRenderer.class) {
         return BOX_SNIFFER;
      }
      if (declaring == HappyGhastRenderer.class) {
         return BOX_HAPPY_GHAST;
      }
      if (declaring == ThrownTridentRenderer.class) {
         return BOX_TRIDENT;
      }
      if (declaring == AbstractMinecartRenderer.class) {
         return BOX_MINECART;
      }
      return BOX_UNKNOWN;
   }

   static Profile profileOf(Class<?> rendererClass) {
      Class<?> box = declaringClass(rendererClass, "getBoundingBoxForCulling", Entity.class, float.class);
      Class<?> sr = declaringClass(rendererClass, "shouldRender", Entity.class, Frustum.class, double.class, double.class, double.class, float.class);
      Class<?> abc = declaringClass(rendererClass, "affectedByCulling", Entity.class);
      Profile p = new Profile(boxKindOf(box), sr != EntityRenderer.class, abc != EntityRenderer.class, box == null ? "?" : box.getSimpleName());
      if (p.box == BOX_UNKNOWN || p.overridesShouldRender) {
         VisWave.log("PROFILE", "renderer=" + rendererClass.getName() + " box=" + p.declaring + " shouldRender=" + (sr == null ? "?" : sr.getSimpleName())
            + " -> vanilla decides");
      }
      return p;
   }

   // ----- per-frame inputs (render thread) -----
   private static @Nullable EntityRenderDispatcher dispatcher;
   private static @Nullable Minecraft mc;
   private static @Nullable Entity player;
   private static @Nullable Entity cameraEntity;
   private static @Nullable TickRateManager tickRates;
   private static boolean runsNormally = true;
   private static float ptLive;
   private static float ptFrozen;
   private static int frameId;
   private static int rendererEpoch;

   public static void beginFrame(Minecraft minecraft, ClientLevel level, int frame) {
      mc = minecraft;
      dispatcher = minecraft.getEntityRenderDispatcher();
      rendererEpoch = ((FastRendererAccess)dispatcher).aeterna$rendererEpoch();
      player = minecraft.player;
      cameraEntity = minecraft.getCameraEntity();
      tickRates = level.tickRateManager();
      runsNormally = tickRates.runsNormally();
      DeltaTracker dt = minecraft.getDeltaTracker();
      ptLive = dt.getGameTimeDeltaPartialTick(true);
      ptFrozen = dt.getGameTimeDeltaPartialTick(false);
      frameId = frame;
      boxEntity = null;
   }

   public static void reset() {
      mc = null;
      dispatcher = null;
      player = null;
      cameraEntity = null;
      tickRates = null;
      boxEntity = null;
   }

   // The partial tick vanilla extracts this entity with: getGameTimeDeltaPartialTick(!isEntityFrozen(entity)).
   public static float entityPartialTick(Entity e) {
      if (runsNormally || tickRates == null) {
         return ptLive;
      }
      return tickRates.isEntityFrozen(e) ? ptFrozen : ptLive;
   }

   public static @Nullable EntityRenderer<?, ?> rendererOf(Entity e) {
      EntityRenderDispatcher d = dispatcher;
      return d == null ? null : ((FastRendererAccess)d).aeterna$fastRendererAccess(e);
   }

   // Renderer profile, kept on the EntityType beside FastRendererAccess's cached renderer (same dispatcher + epoch, so a
   // resource reload rebuilds it). Avatars (renderer per skin model) never hold a cached renderer: looked up each time.
   static @Nullable Profile cachedProfile(Entity e) {
      EntityRenderDispatcher d = dispatcher;
      if (d == null) {
         return null;
      }
      RendererCacheHolder holder = (RendererCacheHolder)(Object)e.getType();
      if (holder.aeterna$cachedDispatcher() == d && holder.aeterna$cachedEpoch() == rendererEpoch
         && holder.aeterna$cullProfile() instanceof Profile p) {
         return p;
      }
      EntityRenderer<?, ?> r = rendererOf(e);
      if (r == null) {
         return null;
      }
      Profile p = profileFor(r);
      if (holder.aeterna$cachedDispatcher() == d && holder.aeterna$cachedEpoch() == rendererEpoch && holder.aeterna$cachedRenderer() == r) {
         holder.aeterna$setCullProfile(p);
      }
      return p;
   }

   // ----- conservative off-view prefilter -----
   // Per box kind, the most computeBox grows the interpolated bounding box on each axis (dragon head and vanilla's inflate
   // included); NaN = growth depends on entity state (happy ghast height, minecart display offset, unknown): exact path only.
   static final double[] PAD_XZ = {0.5, 1.0, 4.0, 1.0 + 0.6F, Double.NaN, 2.0, Double.NaN, Double.NaN};
   static final double[] PAD_Y = {0.5, 1.0, 1.0, 1.0 + 0.6F, Double.NaN, 2.0, Double.NaN, Double.NaN};
   // covers the double rounding of computeBox's lerp and pad sums (a few ulps of a world coordinate)
   static final double PREFILTER_SLACK = 1.0 / 16.0;
   static double sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ;

   // Superset of exactBoxes' frustum box for every partial tick and equipment: bb united with bb moved back to the old
   // position (d = old - current), padded. False = no superset (kind, inverted or NaN box): take the exact path.
   static boolean supersetBox(int kind, double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double dx, double dy, double dz) {
      if (kind < 0 || kind >= PAD_XZ.length || Double.isNaN(PAD_XZ[kind])) {
         return false;
      }
      if (!(minX <= maxX && minY <= maxY && minZ <= maxZ)) {
         return false;
      }
      double pxz = PAD_XZ[kind] + PREFILTER_SLACK;
      double py = PAD_Y[kind] + PREFILTER_SLACK;
      sMinX = Math.min(minX, minX + dx) - pxz;
      sMinY = Math.min(minY, minY + dy) - py;
      sMinZ = Math.min(minZ, minZ + dz) - pxz;
      sMaxX = Math.max(maxX, maxX + dx) + pxz;
      sMaxY = Math.max(maxY, maxY + dy) + py;
      sMaxZ = Math.max(maxZ, maxZ + dz) + pxz;
      return sMinX <= sMaxX && sMinY <= sMaxY && sMinZ <= sMaxZ;
   }

   // True = the frustum misses the superset, so it misses the exact frustum box too (the test only grows with the box):
   // vanilla's shouldRender is false whatever the equipment or distance. Never true where the exact path decides otherwise
   // off view: no renderer, shouldRender / affectedByCulling overrides, the player's vehicle, leashed.
   static boolean offViewSuperset(Entity e, Frustum frustum) {
      Profile p = cachedProfile(e);
      if (p == null || p.overridesShouldRender || p.overridesAffectedByCulling) {
         return false;
      }
      if (player != null && e.hasIndirectPassenger(player)) {
         return false;
      }
      if (e instanceof Leashable leashable && leashable.getLeashHolder() != null) {
         return false;
      }
      AABB bb = e.getBoundingBox();
      if (!supersetBox(p.box, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ, e.xOld - e.getX(), e.yOld - e.getY(), e.zOld - e.getZ())) {
         return false;
      }
      return !((FrustumAccessor)frustum).aeterna$testAab(sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ);
   }

   // ----- the exact culling box of the entity last boxed this frame -----
   private static @Nullable Entity boxEntity;
   private static int boxFrame = -1;
   private static int boxStatus;
   private static @Nullable EntityRenderer<?, ?> boxRenderer;
   private static float boxPt;
   // culling box (Sodium's test box) and frustum box (vanilla's inflate(0.5) / NaN fallback)
   public static double cMinX, cMinY, cMinZ, cMaxX, cMaxY, cMaxZ;
   public static double fMinX, fMinY, fMinZ, fMaxX, fMaxY, fMaxZ;

   // Builds (once per entity per frame) the exact culling + frustum boxes at the drawn position. VISIBLE = boxes valid, else UND_*.
   public static int box(Entity e) {
      if (e == boxEntity && boxFrame == frameId) {
         return boxStatus;
      }
      boxEntity = e;
      boxFrame = frameId;
      boxStatus = computeBox(e);
      return boxStatus;
   }

   public static @Nullable EntityRenderer<?, ?> boxRenderer() {
      return boxRenderer;
   }

   public static float boxPartialTick() {
      return boxPt;
   }

   private static int computeBox(Entity e) {
      EntityRenderer<?, ?> r = rendererOf(e);
      boxRenderer = r;
      if (r == null) {
         return UND_NO_RENDERER;
      }
      Profile p = profileFor(r);
      if (p.overridesShouldRender) {
         return UND_RENDERER;
      }
      if (p.box == BOX_UNKNOWN) {
         return UND_BOX;
      }
      float pt = entityPartialTick(e);
      boxPt = pt;
      int kind = p.box;
      // LivingEntityRenderer: dragon head on the head slot -> inflate(0.5, 0.5, 0.5)
      boolean dragonHead = (kind == BOX_LIVING || kind == BOX_ILLUSIONER || kind == BOX_SNIFFER || kind == BOX_HAPPY_GHAST)
         && e instanceof LivingEntity living && living.getItemBySlot(EquipmentSlot.HEAD).is(Items.DRAGON_HEAD);
      double cartDy = 0.0;
      if (kind == BOX_MINECART && e instanceof AbstractMinecart cart && !cart.getDisplayBlockState().isAir()) {
         cartDy = cart.getDisplayOffset() * 0.75F / 16.0F;
      }
      AABB bb = e.getBoundingBox();
      exactBoxes(kind, dragonHead, kind == BOX_HAPPY_GHAST ? e.getBbHeight() : 0.0F, cartDy, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ,
         e.xOld, e.yOld, e.zOld, e.getX(), e.getY(), e.getZ(), pt);
      if (VisWave.shadow) {
         shadowBox(e, r, pt);
      }
      return VISIBLE;
   }

   // computeBox's arithmetic on plain inputs: fills cMin/cMax (culling box) and fMin/fMax (frustum box).
   static void exactBoxes(int kind, boolean dragonHead, float height, double cartDy, double bbMinX, double bbMinY, double bbMinZ,
      double bbMaxX, double bbMaxY, double bbMaxZ, double xOld, double yOld, double zOld, double x, double y, double z, float pt) {
      double ox = 0.0;
      double oy = 0.0;
      double oz = 0.0;
      // Entity.getInterpolatedBoundingBox: bb moved by lerp(pt, old, cur) - cur unless old == cur on every axis.
      if (!(xOld == x && yOld == y && zOld == z)) {
         ox = lerp(pt, xOld, x) - x;
         oy = lerp(pt, yOld, y) - y;
         oz = lerp(pt, zOld, z) - z;
      }
      double minX = bbMinX + ox;
      double minY = bbMinY + oy;
      double minZ = bbMinZ + oz;
      double maxX = bbMaxX + ox;
      double maxY = bbMaxY + oy;
      double maxZ = bbMaxZ + oz;
      if (kind == BOX_LIVING || kind == BOX_ILLUSIONER || kind == BOX_SNIFFER || kind == BOX_HAPPY_GHAST) {
         if (dragonHead) {
            minX -= 0.5; minY -= 0.5; minZ -= 0.5; maxX += 0.5; maxY += 0.5; maxZ += 0.5;
         }
         if (kind == BOX_ILLUSIONER) {
            minX -= 3.0; minZ -= 3.0; maxX += 3.0; maxZ += 3.0;
         } else if (kind == BOX_SNIFFER) {
            double g = 0.6F;
            minX -= g; minY -= g; minZ -= g; maxX += g; maxY += g; maxZ += g;
         } else if (kind == BOX_HAPPY_GHAST) {
            minY = minY - height / 2.0F;
         }
      } else if (kind == BOX_TRIDENT) {
         minX -= 1.5; minY -= 1.5; minZ -= 1.5; maxX += 1.5; maxY += 1.5; maxZ += 1.5;
      } else if (kind == BOX_MINECART) {
         if (cartDy < 0.0) {
            minY += cartDy;
         } else {
            maxY += cartDy;
         }
      }
      cMinX = minX; cMinY = minY; cMinZ = minZ; cMaxX = maxX; cMaxY = maxY; cMaxZ = maxZ;
      double i = VANILLA_FRUSTUM_INFLATE;
      fMinX = minX - i; fMinY = minY - i; fMinZ = minZ - i; fMaxX = maxX + i; fMaxY = maxY + i; fMaxZ = maxZ + i;
      boolean nan = Double.isNaN(fMinX) || Double.isNaN(fMinY) || Double.isNaN(fMinZ) || Double.isNaN(fMaxX) || Double.isNaN(fMaxY) || Double.isNaN(fMaxZ);
      if (nan || ((fMaxX - fMinX) + (fMaxY - fMinY) + (fMaxZ - fMinZ)) / 3.0 == 0.0) {
         double h = VANILLA_NAN_BOX_HALF;
         fMinX = x - h; fMinY = y - h; fMinZ = z - h; fMaxX = x + h; fMaxY = y + h; fMaxZ = z + h;
      }
   }

   private static double lerp(float pt, double a, double b) {
      return a + pt * (b - a);
   }

   // Shadow: the renderer's own (allocating) getBoundingBoxForCulling must equal the replicated box.
   private static void shadowBox(Entity e, EntityRenderer<?, ?> r, float pt) {
      VisWave.inc(VisWave.BOX_CHECKS);
      AABB real = ((EntityRendererInvoker)r).aeterna$getBoundingBoxForCulling(e, pt);
      if (real.minX != cMinX || real.minY != cMinY || real.minZ != cMinZ || real.maxX != cMaxX || real.maxY != cMaxY || real.maxZ != cMaxZ) {
         VisWave.inc(VisWave.BOX_MISMATCH);
         VisWave.log("SHADOW_BOX", "type=" + e.getType() + " renderer=" + r.getClass().getSimpleName() + " real=" + real
            + " ours=[" + cMinX + "," + cMinY + "," + cMinZ + " -> " + cMaxX + "," + cMaxY + "," + cMaxZ + "]");
      }
   }

   // ----- Sodium -----

   // Sodium section test of a box; every Sodium query goes through the post-load grace.
   public static boolean sodiumBoxVisible(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
      if (SpatialVisibilityCache.inLoadGrace()) {
         VisWave.inc(VisWave.GRACE_VISIBLE);
         inexact = true;
         return true;
      }
      VisWave.inc(VisWave.SODIUM_QUERIES);
      return ModCompat.isBoxVisibleInSodium(minX, minY, minZ, maxX, maxY, maxZ);
   }

   public static boolean appearsGlowing(Entity e) {
      Minecraft m = mc;
      return m != null ? m.shouldEntityAppearGlowing(e) : e.isCurrentlyGlowing();
   }

   // Camera and local player are left to vanilla (its extract loop has camera rules). Needs beginFrame this frame.
   // set when the last evaluate's VISIBLE leaned visible where vanilla + Sodium may not (load grace, Sodium sections unreadable)
   private static boolean inexact;

   // the last evaluate returned VISIBLE exactly as vanilla's LevelExtractor.isEntityVisible would answer it
   public static boolean lastVisibleExact() {
      return !inexact;
   }

   public static int evaluate(Entity e, Frustum frustum, double camX, double camY, double camZ) {
      inexact = false;
      int view = viewTest(e, frustum, camX, camY, camZ);
      if (view != VISIBLE) {
         return view;
      }
      if (player != null && e.hasIndirectPassenger(player)) {
         return sectionReady(e) ? VISIBLE : HIDDEN_SECTION;
      }
      // Sodium ANDs its answer with shouldRender, so testing it last changes no answer, only the reason: off view wins over
      // occluded, so a keep-name-tag mode never keeps a tag vanilla would not draw unoccluded. Named / glowing kept first.
      boolean mayCull = sodiumMayCull(ModCompat.sodiumEntityCulling(), appearsGlowing(e), e.shouldShowName(),
         (cMaxX - cMinX) * (cMaxY - cMinY) * (cMaxZ - cMinZ));
      if (mayCull && !sodiumBoxVisible(cMinX, cMinY, cMinZ, cMaxX, cMaxY, cMaxZ)
         && !com.engineerclient.culling.EntityCulling.keepsInHiddenRoom(e)) {
         return HIDDEN_SODIUM;
      }
      return sectionReady(e) ? VISIBLE : HIDDEN_SECTION;
   }

   // evaluate's first steps: HIDDEN_DISTANCE / HIDDEN_FRUSTUM = vanilla draws nothing of it this frame, whatever any other
   // rule says. VISIBLE = in view (or the player rides it), UND_* = vanilla decides.
   public static int viewTest(Entity e, Frustum frustum, double camX, double camY, double camZ) {
      if (e == cameraEntity || e == player) {
         return UND_CAMERA;
      }
      if (offViewSuperset(e, frustum)) {
         VisWave.inc(VisWave.PREFILTER_SKIP);
         if (VisWave.shadow) {
            VisWave.inc(VisWave.PREFILTER_CHECKS);
            int exact = exactViewTest(e, frustum, camX, camY, camZ);
            if (!isHidden(exact)) {
               VisWave.inc(VisWave.PREFILTER_MISMATCH);
               VisWave.log("SHADOW_PREFILTER", "type=" + e.getType() + " id=" + e.getId() + " exact=" + exact + " pos=" + e.position());
               return exact;
            }
         }
         // the exact test may say HIDDEN_DISTANCE: same answer (hidden), counted as frustum
         return HIDDEN_FRUSTUM;
      }
      return exactViewTest(e, frustum, camX, camY, camZ);
   }

   static int exactViewTest(Entity e, Frustum frustum, double camX, double camY, double camZ) {
      int st = box(e);
      if (st != VISIBLE) {
         return st;
      }
      if (player != null && e.hasIndirectPassenger(player)) {
         return VISIBLE;
      }
      if (!e.shouldRender(camX, camY, camZ)) {
         return HIDDEN_DISTANCE;
      }
      EntityRenderer<?, ?> r = boxRenderer;
      @SuppressWarnings("unchecked")
      boolean affected = r == null || ((EntityRendererInvoker)r).aeterna$affectedByCulling(e);
      if (affected && !((FrustumAccessor)frustum).aeterna$testAab(fMinX, fMinY, fMinZ, fMaxX, fMaxY, fMaxZ)) {
         // vanilla still shows it when the leash to its holder crosses the view: let vanilla decide
         if (e instanceof Leashable leashable && leashable.getLeashHolder() != null) {
            return UND_LEASH;
         }
         return HIDDEN_FRUSTUM;
      }
      return VISIBLE;
   }

   // LevelExtractor.isEntityVisible's second half: outside build height, or the entity's section is compiled.
   public static boolean sectionReady(Entity e) {
      Minecraft m = mc;
      if (m == null || m.level == null) {
         inexact = true;
         return true;
      }
      int by = e.getBlockY();
      if (m.level.isOutsideBuildHeight(by)) {
         return true;
      }
      if (ModCompat.sodiumAvailable()) {
         // unknown (handle not bound) = ready: never hide more than vanilla
         if (!ModCompat.sodiumSectionsReadable()) {
            inexact = true;
            return true;
         }
         return ModCompat.isSectionBuiltInSodium(e.getBlockX() >> 4, by >> 4, e.getBlockZ() >> 4);
      }
      long fade = net.minecraft.util.Util.toMillis(m.options.chunkSectionFadeInTime().get());
      return m.levelRenderer.isSectionCompiledAndVisible(e.blockPosition(), fade);
   }

   // Engine-drawn residents (vanilla never sees them): undecided cases go to vanilla's own dispatcher (allocating, rare).
   public static int evaluateResident(Entity e, Frustum frustum, double camX, double camY, double camZ) {
      int r = evaluate(e, frustum, camX, camY, camZ);
      if (!isUndecided(r)) {
         return r;
      }
      EntityRenderDispatcher d = dispatcher;
      if (d == null) {
         return VISIBLE;
      }
      boolean v = d.shouldRender(e, frustum, camX, camY, camZ, entityPartialTick(e)) || (player != null && e.hasIndirectPassenger(player));
      if (!v) {
         return HIDDEN_FRUSTUM;
      }
      return sectionReady(e) ? VISIBLE : HIDDEN_SECTION;
   }

   // The shadow's section oracle: vanilla's own LevelRenderer call (Sodium's LevelRendererMixin answers it from its section
   // tree), never sectionReady's bound handle. Reusing sectionReady here made the shadow agree with itself, so a wrong handle
   // or a wrong section could never show up as a mismatch.
   static boolean vanillaSectionVisible(Entity e) {
      Minecraft m = mc;
      if (m == null || m.level == null) {
         return true;
      }
      if (m.level.isOutsideBuildHeight(e.getBlockY())) {
         return true;
      }
      long fade = net.minecraft.util.Util.toMillis(m.options.chunkSectionFadeInTime().get());
      return m.levelRenderer.isSectionCompiledAndVisible(e.blockPosition(), fade);
   }

   // Shadow: vanilla's own dispatcher answer for an entity we hid (mismatch = we hid something vanilla shows).
   public static void shadowVerifyHidden(Entity e, Frustum frustum, double camX, double camY, double camZ, int reason, String path) {
      EntityRenderDispatcher d = dispatcher;
      if (d == null) {
         return;
      }
      VisWave.inc(VisWave.SHADOW_CHECKS);
      float pt = entityPartialTick(e);
      boolean vanilla = (d.shouldRender(e, frustum, camX, camY, camZ, pt) || (player != null && e.hasIndirectPassenger(player))) && vanillaSectionVisible(e);
      if (vanilla) {
         VisWave.inc(VisWave.SHADOW_MISMATCH);
         VisWave.log("SHADOW", "path=" + path + " reason=" + reason + " type=" + e.getType() + " id=" + e.getId()
            + " pos=" + e.position() + " named=" + e.shouldShowName());
      }
   }
}
