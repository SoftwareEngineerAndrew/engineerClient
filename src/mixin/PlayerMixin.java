package com.engineerclient.mixin;
import com.engineerclient.dungeon.Dungeonbreaker; import com.engineerclient.p3sim.SimItems; import com.engineerclient.skyblock.Arrows; import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Minecraft; import net.minecraft.client.player.LocalPlayer; import net.minecraft.world.entity.*; import net.minecraft.world.entity.player.Player; import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level; import net.minecraft.world.level.block.state.BlockState; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
@Mixin(Player.class)
public abstract class PlayerMixin extends LivingEntity {
protected PlayerMixin(EntityType<? extends LivingEntity> type, Level level) { super(type, level); }
@Inject(method = "tick", at = @At("HEAD")) private void ec$noShortbowPullback(CallbackInfo ci) { if ((Object) this != Minecraft.getInstance().player || !Arrows.INSTANCE.clears(useItem)) return; useItem = ItemStack.EMPTY; useItemRemaining = 0; }
@ModifyReturnValue(method = "getDestroySpeed", at = @At("RETURN")) private float ec$zeroPing(float speed, BlockState state) { return (Object) this instanceof LocalPlayer && Dungeonbreaker.zeroPing() ? 1500f : speed; }
@Inject(method = "getProjectile", at = @At("HEAD"), cancellable = true)
private void ec$quiver(ItemStack heldWeapon, CallbackInfoReturnable<ItemStack> cir) { ItemStack arrow = SimItems.quiverArrow((Player) (Object) this, heldWeapon); if (arrow != null) cir.setReturnValue(arrow); }
}
