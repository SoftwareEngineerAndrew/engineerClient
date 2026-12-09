package com.adm.mixin.mixins;

import com.adm.events.RenderBossBarEvent;
import com.adm.events.core.PostGuard;
import com.adm.features.impl.dungeon.BloodCamp;
import com.engineerclient.performance.HookStats;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.LerpingBossEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.BossEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Zero-alloc per bar: the bar cancel wraps extractBar's only call (in extractRenderState; was a cancellable HEAD inject = one
// CallbackInfo per bar per extract) and posts a reused RenderBossBarEvent; the Watcher name swap reads getName's value with the
// loop's LerpingBossEvent local (was @WrapOperation = Object[] + Operation per bar). Pinned by HookWaveTest against 26.3 bytecode.
@Mixin(BossHealthOverlay.class)
public abstract class BossBarHealthOverlayMixin {

    @WrapWithCondition(
        method = "extractRenderState",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/BossHealthOverlay;extractBar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IILnet/minecraft/world/BossEvent;)V")
    )
    private boolean adm$allowBar(BossHealthOverlay self, GuiGraphicsExtractor graphics, int x, int y, BossEvent event) {
        HookStats.bossBarGateCalls++;
        if (!PostGuard.wants(RenderBossBarEvent.class)) return true;
        RenderBossBarEvent e = RenderBossBarEvent.acquire(event);
        try {
            return !e.postAndCatch();
        } finally {
            RenderBossBarEvent.release(e);
        }
    }

    @ModifyExpressionValue(
        method = "extractRenderState",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/LerpingBossEvent;getName()Lnet/minecraft/network/chat/Component;")
    )
    private Component adm$bossBarName(Component name, @Local LerpingBossEvent event) {
        return BloodCamp.barName(event, name);
    }
}
