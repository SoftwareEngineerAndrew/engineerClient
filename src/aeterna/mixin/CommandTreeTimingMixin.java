package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.brigadier.CommandDispatcher;
import io.github.aeterna.CommandTreeTiming;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

// P57 step 1 (CommandTreeTiming). ~0.7 trees/s at most (210 per 300 s clear), so MixinExtras' per-call allocation is irrelevant here. The WrapMethod wraps every
// other hook on handleCommands (Fabric's merge, the recorder's RETURN inject); getRoot (26.3 javap @32) is vanilla's decode.
@Mixin(ClientPacketListener.class)
abstract class CommandTreeTimingMixin {
   @Shadow
   private CommandDispatcher<ClientSuggestionProvider> commands;

   @WrapMethod(method = "handleCommands")
   private void aeterna$timeTree(ClientboundCommandsPacket packet, Operation<Void> original) {
      // the netty pass throws from ensureRunningOnSameThread (offset 9) before anything is timed: never let it reset the game
      // thread's figures while a previous tree is being handled (audit 3)
      if (!net.minecraft.client.Minecraft.getInstance().isSameThread()) {
         original.call(packet);
         return;
      }
      CommandTreeTiming.beginTree();
      long t0 = System.nanoTime();
      original.call(packet);
      // reached only on the game-thread pass: the netty pass throws from ensureRunningOnSameThread to hop threads
      CommandTreeTiming.endTree(System.nanoTime() - t0, this.commands == null ? null : this.commands.getRoot());
   }

   @WrapOperation(method = "handleCommands", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/network/protocol/game/ClientboundCommandsPacket;getRoot(Lnet/minecraft/commands/CommandBuildContext;Lnet/minecraft/network/protocol/game/ClientboundCommandsPacket$NodeBuilder;)Lcom/mojang/brigadier/tree/RootCommandNode;"))
   private com.mojang.brigadier.tree.RootCommandNode<?> aeterna$timeRoot(ClientboundCommandsPacket packet, CommandBuildContext context,
      ClientboundCommandsPacket.NodeBuilder<?> builder, Operation<com.mojang.brigadier.tree.RootCommandNode<?>> original) {
      long t0 = System.nanoTime();
      try {
         return original.call(packet, context, builder);
      } finally {
         CommandTreeTiming.root(System.nanoTime() - t0);
      }
   }
}
