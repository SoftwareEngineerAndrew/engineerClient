package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Skips Sodium Extra FrameCounter.onFrame() alloc + 500 ms percentile sort while its FPS overlay and F3 both hidden.
@Pseudo
@Mixin(targets = "me.flashyreese.mods.sodiumextra.client.FrameCounter", remap = false)
abstract class SodiumExtraFrameCounterMixin {
   @Unique
   private static boolean aeterna$initAttempted;

   @Unique
   private static boolean aeterna$initSucceeded;

   @Unique
   private static Object aeterna$cachedExtraSettings;

   @Unique
   private static Field aeterna$showFpsField;

   @Unique
   private static Field aeterna$showFpsExtendedField;

   @Unique
   private static boolean aeterna$cachedFpsEnabled = true;

   @Unique
   private static int aeterna$pollCountdown;

   @Unique
   private static boolean aeterna$isSodiumExtraFpsEnabled() {
      if (!aeterna$initAttempted) {
         aeterna$initAttempted = true;
         try {
            Class<?> clientMod = Class.forName("me.flashyreese.mods.sodiumextra.client.SodiumExtraClientMod");
            Method optionsMethod = clientMod.getMethod("options");
            Object opts = optionsMethod.invoke(null);
            Field extraSettingsField = opts.getClass().getField("extraSettings");
            Object extra = extraSettingsField.get(opts);
            Class<?> extraClass = extra.getClass();
            aeterna$cachedExtraSettings = extra;
            aeterna$showFpsField = extraClass.getField("showFps");
            aeterna$showFpsExtendedField = extraClass.getField("showFPSExtended");
            aeterna$initSucceeded = true;
            aeterna$cachedFpsEnabled = aeterna$showFpsField.getBoolean(extra) || aeterna$showFpsExtendedField.getBoolean(extra);
            aeterna$pollCountdown = 128;
         } catch (Throwable t) {
            Aeterna.LOG.warn("SodiumExtraFrameCounterMixin reflection init failed; keeping FrameCounter active", t);
            aeterna$initSucceeded = false;
            aeterna$cachedFpsEnabled = true;
         }
         return aeterna$cachedFpsEnabled;
      }
      if (!aeterna$initSucceeded) {
         return true;
      }
      if (--aeterna$pollCountdown <= 0) {
         aeterna$pollCountdown = 128;
         try {
            Object extra = aeterna$cachedExtraSettings;
            aeterna$cachedFpsEnabled = aeterna$showFpsField.getBoolean(extra) || aeterna$showFpsExtendedField.getBoolean(extra);
         } catch (Throwable t) {
            aeterna$cachedFpsEnabled = true;
         }
      }
      return aeterna$cachedFpsEnabled;
   }

   @Inject(method = "onFrame", at = @At("HEAD"), cancellable = true, remap = false)
   private void aeterna$skipHiddenFrameCounter(CallbackInfo ci) {
      if (!Aeterna.enabled) {
         return;
      }
      Minecraft mc = Minecraft.getInstance();
      if (mc != null && mc.debugEntries != null && mc.debugEntries.isOverlayVisible()) {
         return;
      }
      if (!aeterna$isSodiumExtraFpsEnabled()) {
         ci.cancel();
      }
   }
}
