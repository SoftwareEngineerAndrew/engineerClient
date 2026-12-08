package io.github.aeterna.mixin;
import java.util.*; import net.minecraft.client.gui.components.*; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(BossHealthOverlay.class)
public interface BossHealthOverlayAccessor {
   @Accessor("events") Map<UUID, LerpingBossEvent> aeterna$events();
}
