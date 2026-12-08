package com.engineerclient.mixin;
import com.adm.features.impl.dungeon.Highlight; import com.engineerclient.render.ScoreboardNametags; import com.engineerclient.render.Visibility; import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.entity.player.AvatarRenderer; import net.minecraft.client.renderer.entity.state.AvatarRenderState; import net.minecraft.world.entity.Avatar; import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At; import org.spongepowered.asm.mixin.injection.Inject; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(AvatarRenderer.class)
public class AvatarRendererMixin {
@Inject(method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V", at = @At("TAIL"))
private void ec$hideArmor(Avatar entity, AvatarRenderState state, float partialTick, CallbackInfo ci) {
if (!Visibility.hidesArmor(entity)) return;
state.headEquipment = state.chestEquipment = state.legsEquipment = state.feetEquipment = ItemStack.EMPTY;
state.headItem.clear();
state.wornHeadType = null;
state.wornHeadProfile = null;
}
@ModifyReturnValue(method = "shouldShowName(Lnet/minecraft/world/entity/Avatar;D)Z", at = @At("RETURN"))
private boolean ec$nameShown(boolean shown, Avatar entity, double distanceSq) { return ScoreboardNametags.ownTag(entity) || (shown && !Highlight.hidesTeammateName(entity)); }
}
