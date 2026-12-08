package com.engineerclient.mixin;
import com.adm.features.impl.dungeon.BetterPartyFinder; import com.adm.features.impl.skyblock.PetDisplay; import com.engineerclient.render.Visibility; import com.engineerclient.skyblock.*;
import com.engineerclient.terminals.Terminals; import com.llamalad7.mixinextras.injector.ModifyExpressionValue; import com.llamalad7.mixinextras.injector.wrapoperation.*; import com.llamalad7.mixinextras.sugar.Local;
import java.util.List; import net.minecraft.client.gui.*; import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen; import net.minecraft.network.chat.Component; import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.*; import net.minecraft.world.item.ItemStack; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
@Mixin(AbstractContainerScreen.class)
public class AbstractContainerScreenMixin {
@Shadow protected Slot hoveredSlot; @Unique private static Slot ec$slot; @ModifyExpressionValue(method = {"extractSlotHighlightBack", "extractSlotHighlightFront"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/inventory/Slot;isHighlightable()Z"))
private boolean ec$highlight(boolean highlightable) { return highlightable && Visibility.highlightsSlot(hoveredSlot); }
@ModifyExpressionValue(method = "extractSlot", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/inventory/Slot;getNoItemIcon()Lnet/minecraft/resources/Identifier;"))
private Identifier ec$emptyIcon(Identifier icon) { return Visibility.emptySlotIcon(icon); }
@WrapOperation(method = "extractSlot", at = { @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;item(Lnet/minecraft/world/item/ItemStack;III)V"), @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fakeItem(Lnet/minecraft/world/item/ItemStack;III)V") })
private void ec$rarity(GuiGraphicsExtractor graphics, ItemStack stack, int x, int y, int seed, Operation<Void> original, @Local(argsOnly = true) Slot slot) {
AbstractContainerScreen<?> self = (AbstractContainerScreen<?>) (Object) this;
Visibility.drawRarity(graphics, stack, x, y, false);
Visibility.drawJunk(graphics, self, slot, stack, x, y);
original.call(graphics, stack, x, y, seed);
Visibility.drawBook(graphics, stack, x, y);
PingMenus.drawQueuedHighlight(graphics, self, slot);
}
@Inject(method = "slotClicked(Lnet/minecraft/world/inventory/Slot;IILnet/minecraft/world/inventory/ContainerInput;)V", at = @At("HEAD"), cancellable = true)
private void ec$protect(Slot slot, int slotId, int button, ContainerInput input, CallbackInfo ci) { if (ItemProtection.blocksClick((AbstractContainerScreen<?>) (Object) this, slot, slotId, button, input)) ci.cancel(); }
@Inject(method = "extractSlot", at = @At("HEAD")) private void ec$extractSlotHead(GuiGraphicsExtractor graphics, Slot slot, int mouseX, int mouseY, CallbackInfo ci) { ec$slot = slot;
try { BetterPartyFinder.INSTANCE.drawSlotBack((AbstractContainerScreen<?>) (Object) this, graphics, slot); } catch (Throwable ignored) {}
}
@Inject(method = "extractSlot", at = @At("RETURN"))
private void ec$partyFinderSlot(GuiGraphicsExtractor graphics, Slot slot, int mouseX, int mouseY, CallbackInfo ci) { try { BetterPartyFinder.INSTANCE.drawSlot((AbstractContainerScreen<?>) (Object) this, graphics, slot); } catch (Throwable ignored) {} }
@Inject(method = "getTooltipFromContainerItem", at = @At("RETURN"), cancellable = true) private void ec$partyFinderTooltip(ItemStack itemStack, CallbackInfoReturnable<List<Component>> cir) { List<Component> original = cir.getReturnValue();
if (original == null) return;
try { List<Component> replaced = BetterPartyFinder.INSTANCE.decorateTooltip((AbstractContainerScreen<?>) (Object) this, itemStack, original); if (replaced != original) cir.setReturnValue(replaced); } catch (Throwable ignored) {}
}
@Inject(method = "onClose", at = @At("HEAD"), cancellable = true) private void ec$holdScreenClose(CallbackInfo ci) { if (PingMenus.shouldHoldScreenClose((AbstractContainerScreen<?>) (Object) this)) ci.cancel(); }
@Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
private void ec$hideEmptyInitialLoad(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) { if (PingMenus.shouldHideEmptyRender((AbstractContainerScreen<?>) (Object) this)) ci.cancel(); }
@Inject(method = "extractSlot", at = @At("TAIL")) private void ec$shadeMiss(GuiGraphicsExtractor graphics, Slot slot, int mouseX, int mouseY, CallbackInfo ci) { ItemProtection.markSlot(graphics, slot); SearchBar.INSTANCE.shadeSlot(graphics, slot); }
@Redirect(method = "extractSlot", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;itemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V"))
private void ec$hideTerminalCount(GuiGraphicsExtractor graphics, Font font, ItemStack itemStack, int x, int y, String countText) {
try { if (ec$slot != null && Terminals.hidesTerminalNumber(ec$slot)) return; } catch (Throwable ignored) {}
String text = countText;
try { text = PetDisplay.countText(itemStack, countText); } catch (Throwable ignored) {}
graphics.itemDecorations(font, itemStack, x, y, text);
}
}
