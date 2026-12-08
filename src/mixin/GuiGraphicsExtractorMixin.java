package com.engineerclient.mixin;
import com.engineerclient.render.ScrollableTooltip; import com.engineerclient.skyblock.ItemTweaks; import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.*; import com.llamalad7.mixinextras.sugar.Local; import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack; import net.minecraft.world.level.Level; import org.joml.*; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.At;
@Mixin(GuiGraphicsExtractor.class)
public class GuiGraphicsExtractorMixin {
@Shadow @Final private Matrix3x2fStack pose; @ModifyExpressionValue(method = "itemCooldown", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemCooldowns;getCooldownPercent(Lnet/minecraft/world/item/ItemStack;F)F"))
private float ec$hideCooldown(float percent) { return ItemTweaks.hidesCooldowns() ? 0f : percent; }
@WrapOperation(method = "item(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;III)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;item(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;III)V"))
private void ec$headScale(GuiGraphicsExtractor self, LivingEntity owner, Level level, ItemStack stack, int x, int y, int seed, Operation<Void> original) {
if (!ItemTweaks.smallHead(stack)) { original.call(self, owner, level, stack, x, y, seed); return; }
pose.pushMatrix();
pose.translate(x * 0.125f + 1f, y * 0.125f + 1f);
pose.scale(0.875f);
original.call(self, owner, level, stack, x, y, seed);
pose.popMatrix();
}
@ModifyExpressionValue(method = "tooltip", at = @At(value = "INVOKE", target = "Lorg/joml/Matrix3x2fStack;pushMatrix()Lorg/joml/Matrix3x2fStack;"))
private Matrix3x2fStack ec$offsetTooltip(Matrix3x2fStack pose, @Local Vector2ic corner) { ScrollableTooltip.place(pose, corner.x(), corner.y()); return pose; }
}
