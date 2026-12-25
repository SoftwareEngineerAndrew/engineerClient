package com.engineerclient.mixin;

import com.engineerclient.render.BossBar;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.LerpingBossEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

@Mixin(BossHealthOverlay.class)
public class BossBarHideMixin {
    @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Ljava/util/Map;values()Ljava/util/Collection;"))
    private Collection<LerpingBossEvent> ec$hideBars(Map<UUID, LerpingBossEvent> events, Operation<Collection<LerpingBossEvent>> original) {
        Collection<LerpingBossEvent> all = original.call(events);
        if (all.isEmpty() || !BossBar.hidesAny()) return all;
        ArrayList<LerpingBossEvent> kept = null;
        int i = 0;
        for (LerpingBossEvent e : all) {
            boolean hide = BossBar.hides(e);
            if (hide && kept == null) {
                kept = new ArrayList<>(all.size());
                int j = 0;
                for (LerpingBossEvent k : all) { if (j++ == i) break; kept.add(k); }
            } else if (!hide && kept != null) kept.add(e);
            i++;
        }
        return kept == null ? all : kept;
    }
}
