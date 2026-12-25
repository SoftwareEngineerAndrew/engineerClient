package io.github.aeterna;

import io.github.aeterna.culling.NameTagVisibility;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;

/**
 * Marks a freshly extracted + finalized entity render state (was EntityRendererNameDisplayMixin's @Inject RETURN on
 * finalizeRenderState). Called at the end of EntityRenderer.createRenderState(Entity, float) and after RenderStateCache's own
 * direct extract + finalize, which are the only two places finalizeRenderState runs.
 */
public final class FreshStateMark {
   public static long marks;

   private FreshStateMark() {
   }

   // A newly constructed state: nothing recorded for it may be replayed. Engine off: nothing reads these fields.
   public static void mark(Entity entity, EntityRenderState state) {
      if (!Aeterna.enabled || !(state instanceof SubmitHolder holder)) {
         return;
      }
      holder.aeterna$setStaticPose(false);
      holder.aeterna$setSubmitStatic(false);
      holder.aeterna$bumpPoseVersion();
      markRefreshed(entity, state);
   }

   // A cached live state re-extracted in place: the replay gate (RenderStateCache.replayGate) decides staticPose / submitStatic / pose version
   // right after, from whether the extracted state equals last frame's.
   public static void markRefreshed(Entity entity, EntityRenderState state) {
      if (!(state instanceof SubmitHolder holder)) {
         return;
      }
      marks++;
      holder.aeterna$setResident(null);
      holder.aeterna$setBaseIsDiscrete(state.isDiscrete);
      int vis;
      if (state.nameTag == null || state.outlineColor != 0) {
         vis = NameTagVisibility.NAMETAG_VISIBLE;
      } else if (!NameTagVisibility.renderStateLosRead()) {
         // only reader (aeterna$cullNametagBehindWall) needs Render Engine + Instant Hide: no ray for a value never read
         vis = NameTagVisibility.NAMETAG_VISIBLE;
         NameTagVisibility.stateLosSkipped++;
      } else {
         Component starCheckName = entity.getCustomName() != null ? entity.getCustomName() : state.nameTag;
         vis = NameTagVisibility.nametagState(entity, starCheckName, Aeterna.alwaysShowStarredThroughWalls && NameTagVisibility.isStarredEntity(entity, starCheckName));
         NameTagVisibility.stateLosComputed++;
      }
      holder.aeterna$setNametagVisible(vis != NameTagVisibility.NAMETAG_HIDDEN);
      holder.aeterna$setNametagPartial(vis == NameTagVisibility.NAMETAG_PARTIAL);
   }
}
