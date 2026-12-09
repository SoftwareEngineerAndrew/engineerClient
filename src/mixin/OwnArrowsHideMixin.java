package com.engineerclient.mixin;

import com.engineerclient.misc.ItemHighlight;
import com.engineerclient.p3sim.P3Sim;
import com.engineerclient.performance.HookStats;
import com.engineerclient.render.Visibility;
import com.engineerclient.secretping.EarlyPickup;
import com.engineerclient.skyblock.Arrows;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.aeterna.culling.SpatialVisibilityCache;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// EC entity hides (arrows, hidden items, sheep, Early Pickup) normally drop the entity in Aeterna's per-frame prefilter
// (SpatialVisibilityCache.filterEntities -> EntityVisibilityBridge.shouldHideByEngineerClient) before vanilla's loop; this
// hook only re-checks entities the prefilter did not decide this frame (engine off, StateVerifier, hide-cache bypass).
// Early Pickup's former cancellable HEAD inject (CallbackInfoReturnable + boxed id lookup per entity per frame) is merged here.
// P3 Sim bots (Visibility Hide Players' sim half, formerly HideBotsSimMixin's cancellable HEAD inject) are not part of the
// prefilter's per-tick hide cache (their hide range moves mid-tick), so they are checked first, every frame.
@Mixin(EntityRenderDispatcher.class)
public class OwnArrowsHideMixin {
    @ModifyReturnValue(method = "shouldRender", at = @At("RETURN"))
    private <E extends Entity> boolean ec$hideEntities(boolean shown, E entity, Frustum frustum, double x, double y, double z, float partialTicks) {
        if (!shown) return false;
        // sim party are mannequins, not players; only exist in the sim
        if (entity instanceof Mannequin) {
            HookStats.simBotChecks++;
            if (P3Sim.hideBot(entity)) {
                HookStats.simBotHidden++;
                return false;
            }
        }
        if (SpatialVisibilityCache.ecHideDecidedThisFrame(entity)) {
            SpatialVisibilityCache.ecHideRechecksSkipped++;
            return true;
        }
        SpatialVisibilityCache.ecHideFallbacks++;
        if (entity instanceof AbstractArrow arrow) {
            boolean inGround = ((ArrowInGroundInvoker) arrow).ec$isInGround();
            return !(Arrows.INSTANCE.hidesGroundedArrows() && inGround || Arrows.INSTANCE.hidesOwnArrow(arrow, inGround));
        }
        if (entity instanceof ItemEntity item) return !EarlyPickup.hides(item) && !ItemHighlight.INSTANCE.hides(item);
        if (entity instanceof Sheep) return !Visibility.INSTANCE.hidesSheep();
        return true;
    }
}
