package com.devgineerclient.mixin;

import java.util.Map;
import java.util.UUID;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.LerpingBossEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Boss bars as HUD draws them, for HudCapture.
@Mixin(BossHealthOverlay.class)
public interface RecBossOverlayAccessor {

    @Accessor("events")
    Map<UUID, LerpingBossEvent> dc$recEvents();
}
