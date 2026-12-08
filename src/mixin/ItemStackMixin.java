package com.engineerclient.mixin;
import com.engineerclient.skyblock.ItemTweaks; import com.llamalad7.mixinextras.injector.ModifyReturnValue; import java.util.function.Consumer; import net.minecraft.core.component.DataComponentType;
import net.minecraft.network.chat.Component; import net.minecraft.world.item.*; import net.minecraft.world.item.component.TooltipDisplay; import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ItemStack.class)
public class ItemStackMixin {
@ModifyReturnValue(method = "getHoverName", at = @At("RETURN")) private Component ec$oldMasterStars(Component name) { return ItemTweaks.hoverName(name); }
@Inject(method = "addToTooltip(Lnet/minecraft/core/component/DataComponentType;Lnet/minecraft/world/item/Item$TooltipContext;Lnet/minecraft/world/item/component/TooltipDisplay;Ljava/util/function/Consumer;Lnet/minecraft/world/item/TooltipFlag;)V", at = @At("HEAD"), cancellable = true)
private void ec$hideVanillaEnchants(DataComponentType<?> type, Item.TooltipContext context, TooltipDisplay display, Consumer<Component> consumer, TooltipFlag flag, CallbackInfo ci) {
if (ItemTweaks.hidesVanillaTooltip(type, (ItemStack) (Object) this)) ci.cancel();
}
}
