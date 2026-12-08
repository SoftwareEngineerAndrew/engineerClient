package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.*; import com.mojang.blaze3d.vertex.PoseStack; import io.github.aeterna.*; import java.util.Map; import net.minecraft.client.entity.ClientAvatarEntity; import net.minecraft.client.renderer.SubmitNodeCollector; import net.minecraft.client.renderer.entity.*; import net.minecraft.client.renderer.entity.player.AvatarRenderer; import net.minecraft.client.renderer.entity.state.*; import net.minecraft.client.renderer.state.level.CameraRenderState; import net.minecraft.server.packs.resources.ResourceManager; import net.minecraft.world.entity.*; import net.minecraft.world.entity.player.PlayerModelType; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderDispatcher.class)
abstract class EntityRenderDispatcherMixin implements FastRendererAccess {
   @Shadow private Map<EntityType<?>, EntityRenderer<?, ?>> renderers;
   @Shadow private Map<PlayerModelType, AvatarRenderer<?>> playerRenderers;
   @Shadow public abstract <T extends Entity> EntityRenderer<? super T, ?> getRenderer(T entity);
   @Shadow public abstract <S extends EntityRenderState> EntityRenderer<?, ? super S> getRenderer(S state);
   @Unique private int aeterna$epoch = 1;
   @Unique private @Nullable AvatarRenderer<?> aeterna$wideRenderer, aeterna$slimRenderer;

   @Inject(method = "onResourceManagerReload", at = @At("RETURN")) private void aeterna$reload(ResourceManager rm, CallbackInfo ci) {
      this.aeterna$epoch++; this.aeterna$wideRenderer = this.playerRenderers.get(PlayerModelType.WIDE); this.aeterna$slimRenderer = this.playerRenderers.get(PlayerModelType.SLIM); Aeterna.clearAllCaches();
   }
   @Override public int aeterna$rendererEpoch() { return this.aeterna$epoch; }
   @Unique private EntityRenderer<?, ?> aeterna$cachedTypeRenderer(EntityType<?> type, @Nullable Entity e, @Nullable EntityRenderState s) {
      RendererCacheHolder h = (RendererCacheHolder)(Object)type;
      if (h.aeterna$cachedDispatcher() == this && h.aeterna$cachedEpoch() == this.aeterna$epoch) return h.aeterna$cachedRenderer();
      EntityRenderer<?, ?> r = this.renderers.get(type);
      if (r == null) r = e != null ? this.getRenderer(e) : this.getRenderer(s);
      if (r != null) h.aeterna$setCachedRenderer(this, this.aeterna$epoch, r);
      return r;
   }
   @Override public EntityRenderer<?, ?> aeterna$fastRendererAccess(Entity e) {
      if (e == null) return null;
      if (!Aeterna.enabled) return this.getRenderer(e);
      if (e instanceof ClientAvatarEntity av) { AvatarRenderer<?> c = this.aeterna$avatarRenderer(av.getSkin().model()); return c != null ? c : this.getRenderer(e); }
      return this.aeterna$cachedTypeRenderer(e.getType(), e, null);
   }
   @Override public EntityRenderer<?, ?> aeterna$fastStateRendererAccess(EntityRenderState s) {
      if (!Aeterna.enabled) return this.getRenderer(s);
      if (s instanceof AvatarRenderState av) { AvatarRenderer<?> c = av.skin != null ? this.aeterna$avatarRenderer(av.skin.model()) : null; return c != null ? c : this.getRenderer(s); }
      return s.entityType == null ? this.getRenderer(s) : this.aeterna$cachedTypeRenderer(s.entityType, null, s);
   }
   @Unique private @Nullable AvatarRenderer<?> aeterna$avatarRenderer(PlayerModelType model) {
      if (model == PlayerModelType.SLIM) { if (this.aeterna$slimRenderer == null) this.aeterna$slimRenderer = this.playerRenderers.get(PlayerModelType.SLIM); if (this.aeterna$slimRenderer != null) return this.aeterna$slimRenderer; }
      if (this.aeterna$wideRenderer == null) this.aeterna$wideRenderer = this.playerRenderers.get(PlayerModelType.WIDE);
      return this.aeterna$wideRenderer;
   }
   @WrapOperation(method = "submit", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
   private void aeterna$replaySubmit(EntityRenderer<?, ?> r, EntityRenderState s, PoseStack ps, SubmitNodeCollector c, CameraRenderState cam, Operation<Void> orig) {
      if (SubmitReplay.tryReplay(r, s, ps, c, cam)) return;
      SubmitNodeCollector target = SubmitReplay.beginRecord(s, ps, c);
      try { orig.call(r, s, ps, target, cam); } finally { if (target != c) SubmitReplay.endRecord(s, ps); }
   }
}
