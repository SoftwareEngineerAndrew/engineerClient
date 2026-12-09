package io.github.aeterna.mixin;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.DeltaTracker;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

// Camera-overlay fast path (RetainedHudCache.extractCameraFast): vignette + vanilla's scope-scale bookkeeping only.
// Targets verified with javap on 26.3: private void extractVignette(GuiGraphicsExtractor, Entity); private float scopeScale.
@Mixin(Hud.class)
public interface HudWaveAccessor {
   @Invoker("extractVignette")
   void aeterna$extractVignette(GuiGraphicsExtractor graphics, @Nullable Entity camera);

   @Accessor("scopeScale")
   float aeterna$scopeScale();

   // hotbar live slots (HotbarLiveSlots): private Player getCameraPlayer(); private void extractSlot(GuiGraphicsExtractor, int,
   // int, DeltaTracker, Player, ItemStack, int)
   @Invoker("getCameraPlayer")
   @Nullable Player aeterna$cameraPlayer();

   @Invoker("extractSlot")
   void aeterna$extractSlot(GuiGraphicsExtractor graphics, int x, int y, DeltaTracker delta, Player player, ItemStack stack, int seed);

   @Accessor("scopeScale")
   void aeterna$setScopeScale(float scale);
}
