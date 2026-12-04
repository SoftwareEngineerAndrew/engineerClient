package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import io.github.aeterna.FastRendererAccess;
import io.github.aeterna.RendererCacheHolder;
import java.util.Map;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.PlayerModelType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderDispatcher.class)
abstract class EntityRenderDispatcherMixin implements FastRendererAccess {
   @Shadow
   private Map<EntityType<?>, EntityRenderer<?, ?>> renderers;

   @Shadow
   private Map<PlayerModelType, AvatarRenderer<?>> playerRenderers;

   @Shadow
   public abstract <T extends Entity> EntityRenderer<? super T, ?> getRenderer(T entity);

   @Shadow
   public abstract <S extends EntityRenderState> EntityRenderer<?, ? super S> getRenderer(S state);

   @Unique
   private int aeterna$epoch = 1;

   @Unique
   private @Nullable AvatarRenderer<?> aeterna$wideRenderer;

   @Unique
   private @Nullable AvatarRenderer<?> aeterna$slimRenderer;

   @Inject(method = "onResourceManagerReload", at = @At("RETURN"))
   private void aeterna$reload(ResourceManager resourceManager, CallbackInfo ci) {
      this.aeterna$epoch++;
      this.aeterna$wideRenderer = this.playerRenderers.get(PlayerModelType.WIDE);
      this.aeterna$slimRenderer = this.playerRenderers.get(PlayerModelType.SLIM);
      Aeterna.clearAllCaches();
   }

   @Override
   public EntityRenderer<?, ?> aeterna$fastRendererAccess(Entity entity) {
      return this.aeterna$getFastRenderer(entity);
   }

   @Override
   public EntityRenderer<?, ?> aeterna$fastStateRendererAccess(EntityRenderState state) {
      return this.aeterna$getFastStateRenderer(state);
   }

   @Override
   public int aeterna$rendererEpoch() {
      return this.aeterna$epoch;
   }

   @Unique
   private EntityRenderer<?, ?> aeterna$getFastRenderer(Entity entity) {
      if (entity == null) {
         return null;
      }
      if (!Aeterna.enabled) {
         return this.getRenderer(entity);
      }

      EntityType<?> type = entity.getType();
      RendererCacheHolder holder = (RendererCacheHolder)(Object)type;
      int epoch = this.aeterna$epoch;
      if (holder.aeterna$cachedDispatcher() == this && holder.aeterna$cachedEpoch() == epoch) {
         return holder.aeterna$cachedRenderer();
      }

      // Check ClientAvatarEntity only on cache miss (players/mannequins are never cached on EntityType
      // because their renderer depends on wide/slim skin model).
      if (entity instanceof net.minecraft.client.entity.ClientAvatarEntity avatar) {
         AvatarRenderer<?> cached = this.aeterna$avatarRenderer(avatar.getSkin().model());
         if (cached != null) {
            return cached;
         }
         return this.getRenderer(entity);
      }

      EntityRenderer<?, ?> renderer = this.renderers.get(type);
      if (renderer == null) {
         renderer = this.getRenderer(entity);
      }
      if (renderer != null) {
         holder.aeterna$setCachedRenderer(this, epoch, renderer);
      }
      return renderer;
   }

   @Unique
   private EntityRenderer<?, ?> aeterna$getFastStateRenderer(EntityRenderState state) {
      if (!Aeterna.enabled) {
         return this.getRenderer(state);
      }

      if (state instanceof AvatarRenderState avatar) {
         AvatarRenderer<?> cached = avatar.skin != null ? this.aeterna$avatarRenderer(avatar.skin.model()) : null;
         if (cached != null) {
            return cached;
         }
         return this.getRenderer(state);
      }

      EntityType<?> type = state.entityType;
      if (type == null) {
         return this.getRenderer(state);
      }
      RendererCacheHolder holder = (RendererCacheHolder)(Object)type;
      int epoch = this.aeterna$epoch;
      if (holder.aeterna$cachedDispatcher() == this && holder.aeterna$cachedEpoch() == epoch) {
         return holder.aeterna$cachedRenderer();
      }

      EntityRenderer<?, ?> renderer = this.renderers.get(type);
      if (renderer == null) {
         renderer = this.getRenderer(state);
      }
      if (renderer != null) {
         holder.aeterna$setCachedRenderer(this, epoch, renderer);
      }
      return renderer;
   }

   @Unique
   private @Nullable AvatarRenderer<?> aeterna$avatarRenderer(PlayerModelType model) {
      if (model == PlayerModelType.SLIM) {
         AvatarRenderer<?> slim = this.aeterna$slimRenderer;
         if (slim == null) {
            slim = this.playerRenderers.get(PlayerModelType.SLIM);
            if (slim != null) {
               this.aeterna$slimRenderer = slim;
            }
         }
         if (slim != null) {
            return slim;
         }
      }

      AvatarRenderer<?> wide = this.aeterna$wideRenderer;
      if (wide == null) {
         wide = this.playerRenderers.get(PlayerModelType.WIDE);
         if (wide != null) {
            this.aeterna$wideRenderer = wide;
         }
      }
      return wide;
   }
}
