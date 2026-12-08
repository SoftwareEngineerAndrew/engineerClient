package com.engineerclient.mixin;
import com.engineerclient.render.BossBar; import com.llamalad7.mixinextras.injector.wrapoperation.Operation; import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation; import java.util.*;
import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.client.gui.components.BossHealthOverlay; import net.minecraft.client.gui.components.LerpingBossEvent; import net.minecraft.world.BossEvent;
import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At; import org.spongepowered.asm.mixin.injection.Inject; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(BossHealthOverlay.class)
public class BossHealthOverlayMixin {
@WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Ljava/util/Map;values()Ljava/util/Collection;"))
private Collection<LerpingBossEvent> ec$hideBars(Map<UUID, LerpingBossEvent> events, Operation<Collection<LerpingBossEvent>> original) {
Collection<LerpingBossEvent> all = original.call(events);
if (all.isEmpty() || !BossBar.hidesAny()) return all;
ArrayList<LerpingBossEvent> kept = null;
int i = 0;
for (LerpingBossEvent e : all) {
boolean hide = BossBar.hides(e);
if (hide && kept == null) { kept = new ArrayList<>(all.size()); int j = 0; for (LerpingBossEvent k : all) { if (j++ == i) break; kept.add(k); } } else if (!hide && kept != null) kept.add(e);
i++;
}
return kept == null ? all : kept;
}
@Inject(method = "extractBar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IILnet/minecraft/world/BossEvent;)V", at = @At("TAIL"))
private void ec$bossBarText(GuiGraphicsExtractor graphics, int x, int y, BossEvent event, CallbackInfo ci) { BossBar.draw(graphics, x, y, event); }
}
