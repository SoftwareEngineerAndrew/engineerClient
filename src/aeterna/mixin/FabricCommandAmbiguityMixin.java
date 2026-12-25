package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.brigadier.AmbiguityConsumer;
import com.mojang.brigadier.CommandDispatcher;
import io.github.aeterna.CommandAmbiguities;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// N05: Fabric's per-join ambiguity walk (diagnostic WARN lines only) moved off the render thread (CommandAmbiguities)
@Mixin(targets = "net.fabricmc.fabric.impl.command.client.ClientCommandInternals", remap = false)
abstract class FabricCommandAmbiguityMixin {
   @SuppressWarnings({"rawtypes"})
   @WrapOperation(method = "finalizeInit", at = @At(value = "INVOKE",
      target = "Lcom/mojang/brigadier/CommandDispatcher;findAmbiguities(Lcom/mojang/brigadier/AmbiguityConsumer;)V"), remap = false)
   private static void aeterna$walkOffThread(CommandDispatcher dispatcher, AmbiguityConsumer consumer, Operation<Void> original) {
      if (!CommandAmbiguities.offThread(dispatcher, consumer, original)) {
         original.call(dispatcher, consumer);
      }
   }
}
