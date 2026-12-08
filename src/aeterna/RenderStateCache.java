package io.github.aeterna;

import io.github.aeterna.culling.*;
import io.github.aeterna.hologram.HologramFastPath;
import io.github.aeterna.mixin.*;
import io.github.aeterna.residency.EntityResident;
import io.github.aeterna.residency.EntityResident.Mode;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.entity.state.*;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.Display.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.squid.Squid;
import net.minecraft.world.entity.boss.enderdragon.*;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.entity.monster.breeze.Breeze;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

public final class RenderStateCache {
   private static int epoch;
   public static long hits, rebuilt, stored;
   private static final int ANIMATION_VALUES = 6;
   private static final float[] ANIM_A = new float[ANIMATION_VALUES], ANIM_B = new float[ANIMATION_VALUES];
   private static boolean frameShadows, frameFirstPerson;

   private RenderStateCache() {}

   public static void newFrame() {
      Minecraft mc = Minecraft.getInstance();
      frameShadows = mc.options.entityShadows().get();
      frameFirstPerson = mc.options.getCameraType().isFirstPerson();
      RefreshRatePacer.beginFrame(mc.getWindow());
   }

   public static void invalidateAll() { epoch++; }
   public static int currentEpoch() { return epoch; }
   public static void invalidate(@Nullable Object entity) { if (entity instanceof CacheHolder h) h.aeterna$setEntry(null); }
   public static boolean sameValue(@Nullable Object a, @Nullable Object b) { return a instanceof ItemStack f && b instanceof ItemStack s ? ItemStack.matches(f, s) : Objects.equals(a, b); }
   private static @Nullable EntityRenderState drop(CacheHolder holder) { holder.aeterna$setEntry(null); return null; }

   public static @Nullable EntityRenderState reuse(Entity entity, float partialTick) {
      if (!Aeterna.enabled || !(entity instanceof CacheHolder holder)) return null;
      Entry entry = holder.aeterna$entry();
      if (entry == null) return null;

      Level level = entity.level(); long now = level.getGameTime(); EntityRenderState state = entry.state;
      if (entry.epoch != epoch || entry.shadows != frameShadows || entry.level != level
         || entity.isInvisible() != state.isInvisible || SpatialVisibilityCache.isDisplayFireFast(entity) != state.displayFireAnimation
         || entity.getVehicle() != entry.vehicle || entity.isVehicle() || entity.isRemoved()) return drop(holder);

      Minecraft mc = Minecraft.getInstance(); EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
      if (entry.movingPaced) {
         if (!Aeterna.refreshRateCap || StateVerifier.active || entity == dispatcher.crosshairPickEntity
            || (entity == mc.getCameraEntity() && !(entity instanceof LocalPlayer && frameFirstPerson))) return drop(holder);
         if (RefreshRatePacer.shouldUpdate(entry.lastAnimUpdateNs)) {
            if (entry.renderer == null || !(state instanceof LivingEntityRenderState)
               || (entity instanceof ClientAvatarEntity avatar && state instanceof AvatarRenderState avatarState && !avatarState.skin.equals(avatar.getSkin()))) return drop(holder);
            ((EntityRendererInvoker)entry.renderer).aeterna$extractRenderState(entity, state, partialTick);
            ((EntityRendererInvoker)entry.renderer).aeterna$finalizeRenderState(entity, state);
            if (!canCache(entity, state, mc, now)) return drop(holder);
            if (state instanceof SubmitHolder sh) {
               sh.aeterna$setStaticPose(false);
               sh.aeterna$setMovingPaced(true);
               sh.aeterna$bumpPoseVersion();
               applyNametagVisibility(entity, state, sh);
            }
            long nextNs = RefreshRatePacer.nextTimestamp(entity.getId(), entry.lastAnimUpdateNs);
            entry.lastAnimUpdateNs = nextNs;
            holder.aeterna$setAnimUpdateNs(nextNs);
            rebuilt++;
            return state;
         }
         // Sub-refresh frame: keep cached limb pose, lerp pos every frame -> no camera/strafe judder.
         state.x = Mth.lerp(partialTick, entity.xOld, entity.getX());
         state.y = Mth.lerp(partialTick, entity.yOld, entity.getY());
         state.z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
         if (dispatcher.camera != null) state.distanceToCameraSq = dispatcher.distanceToSqr(entity);
         if (state instanceof SubmitHolder sh) applyNametagVisibility(entity, state, sh);
         hits++;
         return state;
      }

      if (!isAt(entity, entry)) {
         if (EntityResident.isRigidCandidate(entity) && entity.getXRot() == entry.xRot && sameYaw(entity, entry) && isSettled(entity, mc, dispatcher, now)) {
            entry.x = entity.getX(); entry.y = entity.getY(); entry.z = entity.getZ();
            state.x = Mth.lerp(partialTick, entity.xOld, entity.getX());
            state.y = Mth.lerp(partialTick, entity.yOld, entity.getY());
            state.z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
         } else return drop(holder);
      }
      if (now >= entry.expires) { holder.aeterna$clearEntryOnly(); return null; }
      if (!isSettled(entity, mc, dispatcher, now)) return drop(holder);
      if (state instanceof DisplayEntityRenderState ds && ds.renderState != ((Display)entity).renderState()) return drop(holder);
      if (entity instanceof LivingEntity l && !matchesAnim(l, partialTick, entry.animation)) return drop(holder);

      EntityRenderer renderer = entry.renderer;
      boolean slowCheck = now >= entry.nextSlowCheck;
      if (slowCheck) {
         boolean valid = outlineColor(mc, entity) == state.outlineColor
            && !(state instanceof LivingEntityRenderState l && l.isInvisibleToPlayer != (state.isInvisible && entity.isInvisibleTo(mc.player)))
            && (com.engineerclient.render.Visibility.INSTANCE.fullbright() || renderer.getPackedLightCoords(entity, partialTick) == state.lightCoords)
            && !(state instanceof LivingEntityRenderState l && l.isInWater != ((LivingEntity)entity).isInWater())
            && !(state instanceof AvatarRenderState a && (a.isSpectator != entity.isSpectator() || !a.skin.equals(((ClientAvatarEntity)entity).getSkin())));
         if (!valid) return drop(holder);
         entry.nextSlowCheck = now + 5L; readNameRanges(entity, entry);
      }

      boolean animTickDue = StateVerifier.active || RefreshRatePacer.shouldUpdate(entry.lastAnimUpdateNs);
      if (animTickDue) {
         entry.lastAnimUpdateNs = RefreshRatePacer.nextTimestamp(entity.getId(), entry.lastAnimUpdateNs);
         if (!entry.staticPose) { state.ageInTicks = entity.tickCount + partialTick; if (state instanceof SubmitHolder sh) sh.aeterna$bumpPoseVersion(); }
         if (state instanceof ArmorStandRenderState stand) stand.wiggle = (float)(now - ((ArmorStand)entity).lastHit) + partialTick;
         if (state instanceof AvatarRenderState avatar && avatar.showCape) {
            float of = avatar.capeFlap, ol = avatar.capeLean, ol2 = avatar.capeLean2;
            ((AvatarRendererInvoker)renderer).aeterna$extractCapeState((Avatar)entity, avatar, partialTick);
            if ((avatar.capeFlap != of || avatar.capeLean != ol || avatar.capeLean2 != ol2) && state instanceof SubmitHolder sh) sh.aeterna$bumpPoseVersion();
         }
      }

      ModCompat.startFrame(entity, state, partialTick);
      if (dispatcher.camera != null) {
         double distSq = dispatcher.distanceToSqr(entity);
         if (!slowCheck && !crosses(entry.nameBuiltAtSq, distSq, entry.nameRangeSq) && !crosses(entry.nameBuiltAtSq, distSq, entry.scoreRangeSq)) state.distanceToCameraSq = distSq;
         else { ((EntityRendererInvoker)renderer).aeterna$extractNameTags(entity, state, partialTick); entry.nameBuiltAtSq = distSq; }
         if (animTickDue && state instanceof DisplayEntityRenderState display) {
            float xRot = dispatcher.camera.xRot(), yRot = dispatcher.camera.yRot();
            if (display.cameraXRot != xRot || display.cameraYRot != yRot) {
               display.cameraXRot = xRot; display.cameraYRot = yRot;
               if (display.renderState != null && display.renderState.billboardConstraints() != BillboardConstraints.FIXED && state instanceof SubmitHolder sh) sh.aeterna$bumpPoseVersion();
            }
         }
         if (state.shadowRadius > 0.0F) ((EntityRendererInvoker)renderer).aeterna$extractShadow(state, mc, level);
      }

      hits++;
      if (state instanceof SubmitHolder sh) {
         applyNametagVisibility(entity, state, sh);
         if (entry.staticPose && state.outlineColor == 0 && entity != mc.getCameraEntity()) {
            EntityResident resident = holder.aeterna$resident();
            if (resident != null) { resident.nameRangeSq = entry.nameRangeSq; sh.aeterna$setResident(resident); }
         }
      }
      if (StateVerifier.active) StateVerifier.check(entity, state, dispatcher.extractEntity(entity, partialTick));
      return state;
   }

   public static void remember(Entity entity, EntityRenderState state, float partialTick) {
      if (!Aeterna.enabled || !(entity instanceof CacheHolder holder) || !isCachedType(entity)) return;
      Minecraft mc = Minecraft.getInstance(); Level level = entity.level(); long now = level.getGameTime();
      if (!canCache(entity, state, mc, now)) { holder.aeterna$setEntry(null); return; }
      rebuilt++;

      boolean staticPose = isStaticPoseEntity(entity);
      EntityRenderer<?, ?> renderer = ((FastRendererAccess)mc.getEntityRenderDispatcher()).aeterna$fastRendererAccess(entity);
      EntityRendererInvoker inv = (EntityRendererInvoker)renderer;
      if (staticPose && entity instanceof Interaction && state.nameTag == null && state.shadowRadius <= 0.0F
         && state.leashStates == null && state.outlineColor == 0 && !state.displayFireAnimation) {
         getOrCreateResident(holder, entity, renderer).promoteToEmptyHologram(SectionPos.asLong(entity.blockPosition()),
            inv.aeterna$getBoundingBoxForCulling(entity, partialTick).inflate(0.5), inv.aeterna$affectedByCulling(entity));
         return;
      }
      if (staticPose && HologramFastPath.isEligible(entity) && entity instanceof ArmorStand stand) {
         EntityResident resident = getOrCreateResident(holder, entity, renderer);
         resident.cachedGlowing = SpatialVisibilityCache.isGlowingFast(entity); resident.lastRawGlowing = entity.isCurrentlyGlowing();
         HologramFastPath.refreshHologramMetadata(resident, stand, renderer, partialTick, now);
         resident.promoteToHologram(SectionPos.asLong(entity.blockPosition()),
            inv.aeterna$getBoundingBoxForCulling(entity, partialTick).inflate(0.5), inv.aeterna$affectedByCulling(entity));
         return;
      }

      boolean movingPaced = Aeterna.refreshRateCap && !StateVerifier.active && !EntityResident.isRigidCandidate(entity)
         && (entity instanceof LocalPlayer || !isStill(entity) || isContinuouslyAnimatedPacedMob(entity) || (entity instanceof LivingEntity l && !sameAnimationEndpoints(l)));
      if (state instanceof SubmitHolder sh) { sh.aeterna$setStaticPose(staticPose && !movingPaced); sh.aeterna$setMovingPaced(movingPaced); sh.aeterna$bumpPoseVersion(); }
      Entry entry = new Entry(entity, state, renderer, staticPose, epoch, frameShadows, level, now);
      entry.movingPaced = movingPaced;
      if (movingPaced) {
         long nextNs = RefreshRatePacer.nextTimestamp(entity.getId(), holder.aeterna$animUpdateNs());
         entry.lastAnimUpdateNs = nextNs; holder.aeterna$setAnimUpdateNs(nextNs);
      } else holder.aeterna$setAnimUpdateNs(0L);
      holder.aeterna$setEntry(entry); stored++;

      if (!movingPaced && staticPose && (isStill(entity) || EntityResident.isRigidCandidate(entity)) && state.outlineColor == 0 && entity != mc.getCameraEntity()) {
         EntityResident resident = holder.aeterna$resident();
         if (resident != null) {
            resident.cachedRenderer = renderer; resident.nameRangeSq = entry.nameRangeSq;
            resident.cachedGlowing = SpatialVisibilityCache.isGlowingFast(entity); resident.lastRawGlowing = entity.isCurrentlyGlowing();
            resident.setBoundsFromBox(inv.aeterna$getBoundingBoxForCulling(entity, partialTick).inflate(0.5), inv.aeterna$affectedByCulling(entity));
            resident.sectionKey = SectionPos.asLong(entity.blockPosition());
            if (resident.mode == Mode.DYNAMIC && Aeterna.gpuRetained) { resident.mode = Mode.SETTLING; resident.settledTick = now; }
            if (state instanceof SubmitHolder sh) sh.aeterna$setResident(resident);
         }
      }
   }

   private static EntityResident getOrCreateResident(CacheHolder holder, Entity entity, EntityRenderer<?, ?> renderer) {
      EntityResident r = holder.aeterna$resident();
      if (r == null) { r = new EntityResident(entity); holder.aeterna$setResident(r); }
      r.cachedRenderer = renderer; return r;
   }

   private static void applyNametagVisibility(Entity entity, EntityRenderState state, SubmitHolder stateHolder) {
      int vis = state.nameTag == null || state.outlineColor != 0 ? NameTagVisibility.NAMETAG_VISIBLE
         : NameTagVisibility.nametagState(entity, state.nameTag, Aeterna.alwaysShowStarredThroughWalls && NameTagVisibility.isStarredEntity(entity, state.nameTag));
      stateHolder.aeterna$setNametagVisible(vis != NameTagVisibility.NAMETAG_HIDDEN);
      boolean partial = vis == NameTagVisibility.NAMETAG_PARTIAL;
      stateHolder.aeterna$setNametagPartial(partial); state.isDiscrete = partial || stateHolder.aeterna$baseIsDiscrete();
   }

   private static void readNameRanges(Entity entity, Entry entry) {
      double name = entity instanceof LivingEntity l ? l.getAttributeValue(Attributes.NAME_TAG_DISTANCE) : 64.0;
      double score = entity instanceof LivingEntity l ? l.getAttributeValue(Attributes.BELOW_NAME_DISTANCE) : 10.0;
      entry.nameRangeSq = name * name; entry.scoreRangeSq = score * score;
   }

   private static boolean crosses(double fromSq, double toSq, double rangeSq) { return (fromSq < rangeSq) != (toSq < rangeSq); }

   private static boolean isCachedType(Entity entity) {
      return (!(entity instanceof LocalPlayer) || (Aeterna.refreshRateCap && frameFirstPerson))
         && (!(entity instanceof Bat || entity instanceof Squid) || (Aeterna.refreshRateCap && !StateVerifier.active))
         && !(entity instanceof EndCrystal) && !(entity instanceof EnderDragon);
   }

   private static boolean isStaticPoseEntity(Entity entity) {
      return !(entity instanceof ItemEntity || entity instanceof ExperienceOrb || entity instanceof Bat || entity instanceof Squid
         || entity instanceof WitherBoss || entity instanceof Blaze || entity instanceof Guardian || entity instanceof Phantom
         || entity instanceof Ghast || entity instanceof Breeze || entity instanceof Allay || entity instanceof Vex);
   }

   public static boolean isContinuouslyAnimatedPaced(boolean refreshRateCap, boolean verifierActive, boolean isLiving, boolean isStaticPose, boolean isGuardian) {
      return refreshRateCap && !verifierActive && isLiving && !isStaticPose && !isGuardian;
   }
   private static boolean isContinuouslyAnimatedPacedMob(Entity e) {
      return isContinuouslyAnimatedPaced(Aeterna.refreshRateCap, StateVerifier.active, e instanceof LivingEntity, isStaticPoseEntity(e), e instanceof Guardian);
   }

   private static void fillAnimation(LivingEntity e, float pt, float[] out) {
      out[0] = e.walkAnimation.position(pt); out[1] = e.walkAnimation.speed(pt); out[2] = e.getSwimAmount(pt);
      out[3] = e.elytraAnimationState.getRotX(pt); out[4] = e.elytraAnimationState.getRotY(pt); out[5] = e.elytraAnimationState.getRotZ(pt);
   }

   private static boolean matchesAnim(LivingEntity e, float pt, float @Nullable [] expected) {
      fillAnimation(e, pt, ANIM_A);
      for (int i = 0; i < ANIMATION_VALUES; i++) if (ANIM_A[i] != (expected == null ? 0.0F : expected[i])) return false;
      return true;
   }

   private static boolean sameAnimationEndpoints(LivingEntity living) {
      fillAnimation(living, 0.0F, ANIM_A); fillAnimation(living, 1.0F, ANIM_B);
      for (int i = 0; i < ANIMATION_VALUES; i++) if (ANIM_A[i] != ANIM_B[i]) return false;
      return true;
   }

   private static boolean canCache(Entity entity, EntityRenderState state, Minecraft mc, long now) {
      if (state.leashStates != null || state.passengerOffset != null || state.displayFireAnimation) return false;
      boolean localFirstPerson = entity instanceof LocalPlayer && frameFirstPerson;
      boolean rigidMoving = EntityResident.isRigidCandidate(entity) && entity.getXRot() == entity.xRotO;
      boolean moving = !isStill(entity) || (entity instanceof LivingEntity l && !sameAnimationEndpoints(l));
      boolean continuousPaced = isContinuouslyAnimatedPacedMob(entity);
      boolean allowMovingPaced = (moving || localFirstPerson || continuousPaced) && Aeterna.refreshRateCap && !StateVerifier.active
         && entity instanceof LivingEntity && (isStaticPoseEntity(entity) || continuousPaced) && !(entity instanceof ArmorStand);
      if (entity.getVehicle() instanceof LivingEntity || entity.isVehicle() || (!isStill(entity) && !rigidMoving && !allowMovingPaced)
         || (!allowMovingPaced && !isSettled(entity, mc, mc.getEntityRenderDispatcher(), now))
         || (allowMovingPaced && (entity == mc.getEntityRenderDispatcher().crosshairPickEntity || (entity == mc.getCameraEntity() && !localFirstPerson) || entity.isRemoved()))) return false;
      if (!allowMovingPaced && entity instanceof LivingEntity l && !sameAnimationEndpoints(l)) return false;

      return switch (entity) {
         case ItemFrame frame -> ModCompat.shouldRetainItemFrames() && state instanceof ItemFrameRenderState fs && fs.mapId == null && isSteady(frame.getItem(), mc);
         case ItemDisplay display -> display.itemRenderState() == null || isSteady(display.itemRenderState().itemStack(), mc);
         case ItemEntity item -> isSteady(item.getItem(), mc);
         case LivingEntity living -> isSteady(living.getMainHandItem(), mc) && isSteady(living.getOffhandItem(), mc) && isSteady(living.getItemBySlot(EquipmentSlot.HEAD), mc);
         default -> true;
      };
   }

   private static boolean isStill(Entity e) {
      return e.getX() == e.xOld && e.getY() == e.yOld && e.getZ() == e.zOld && e.getYRot() == e.yRotO && e.getXRot() == e.xRotO
         && (!(e instanceof LivingEntity l) || (l.yBodyRot == l.yBodyRotO && l.yHeadRot == l.yHeadRotO));
   }

   private static boolean sameYaw(Entity entity, Entry entry) {
      if (entity.getYRot() != entry.yRot) return false;
      if (entity instanceof LivingEntity l) return l.yBodyRot == entry.bodyRot && l.yBodyRot == l.yBodyRotO && l.yHeadRot == entry.headRot && l.yHeadRot == l.yHeadRotO;
      return entity.getYRot() == entity.yRotO;
   }

   private static boolean isAt(Entity e, Entry entry) {
      return isStill(e) && e.getX() == entry.x && e.getY() == entry.y && e.getZ() == entry.z && e.getYRot() == entry.yRot && e.getXRot() == entry.xRot
         && (!(e instanceof LivingEntity l) || (l.yBodyRot == entry.bodyRot && l.yHeadRot == entry.headRot));
   }

   private static boolean isSettled(Entity entity, Minecraft mc, EntityRenderDispatcher dispatcher, long now) {
      if (entity == dispatcher.crosshairPickEntity || entity == mc.getCameraEntity() || entity.isRemoved()) return false;
      if (entity instanceof ArmorStand stand) return stand.hurtTime <= 0 && stand.deathTime <= 0 && now - stand.lastHit >= 5L;
      if (entity instanceof LivingEntity l && (l.hurtTime > 0 || l.deathTime > 0 || l.getFallFlyingTicks() > 0 || l.isSwinging()
         || l.getTicksSinceLastKineticHitFeedback(0.0F) != 0.0F || l.isUsingItem() || l.getSwingAnimation(0.0F) != 0.0F || l.getSwingAnimation(1.0F) != 0.0F)) return false;
      return !(entity instanceof Display d && (d.calculateInterpolationProgress(0.0F) < 1.0F || ((DisplayAccessor)d).aeterna$updatePending()));
   }

   private static boolean isSteady(ItemStack stack, Minecraft mc) {
      if (stack.isEmpty()) return true;
      if (stack.is(Items.CLOCK) || stack.is(Items.COMPASS) || stack.is(Items.RECOVERY_COMPASS)) return false;
      ResolvableProfile profile = stack.get(DataComponents.PROFILE);
      return profile == null || mc.playerSkinRenderCache().lookup(profile).isDone();
   }

   private static int outlineColor(Minecraft mc, Entity entity) { return mc.shouldEntityAppearGlowing(entity) ? ARGB.opaque(entity.getTeamColor()) : 0; }

   public static final class Entry {
      final EntityRenderState state; final EntityRenderer<?, ?> renderer; final boolean staticPose, shadows; final int epoch; final Level level;
      double x, y, z, nameRangeSq, scoreRangeSq, nameBuiltAtSq; final float yRot, xRot, bodyRot, headRot;
      final @Nullable Entity vehicle; final float @Nullable [] animation; final long expires; long nextSlowCheck, lastAnimUpdateNs; boolean movingPaced;

      Entry(Entity entity, EntityRenderState state, EntityRenderer<?, ?> renderer, boolean staticPose, int epoch, boolean shadows, Level level, long now) {
         this.state = state; this.renderer = renderer; this.staticPose = staticPose; this.epoch = epoch; this.shadows = shadows; this.level = level;
         this.x = entity.getX(); this.y = entity.getY(); this.z = entity.getZ(); this.yRot = entity.getYRot(); this.xRot = entity.getXRot();
         this.bodyRot = entity instanceof LivingEntity l ? l.yBodyRot : 0.0F; this.headRot = entity instanceof LivingEntity l ? l.yHeadRot : 0.0F;
         this.vehicle = entity.getVehicle();
         if (entity instanceof LivingEntity living && !RenderStateCache.matchesAnim(living, 1.0F, null)) {
            float[] anim = new float[ANIMATION_VALUES]; RenderStateCache.fillAnimation(living, 1.0F, anim); this.animation = anim;
         } else this.animation = null;
         int id = entity.getId(); this.nextSlowCheck = now + 1L + Math.floorMod(id, 5); this.expires = now + 1200L + Math.floorMod(id, 200);
         this.nameBuiltAtSq = state.distanceToCameraSq; RenderStateCache.readNameRanges(entity, this);
      }
   }
}
