package io.github.aeterna.mixin;

import io.github.aeterna.NameInputEpochs;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// P11 (NameInputEpochs): every writer of Scoreboard.teamsByPlayer, and a new scoreboard, on the client. Rare events.
@Mixin(Scoreboard.class)
abstract class ScoreboardTeamEpochMixin {
   private boolean aeterna$client() {
      return !((Object)this instanceof ServerScoreboard);
   }

   @Inject(method = "<init>", at = @At("TAIL"))
   private void aeterna$created(CallbackInfo ci) {
      if (this.aeterna$client()) {
         NameInputEpochs.teamChanged();
      }
   }

   @Inject(method = "addPlayerToTeam", at = @At("RETURN"))
   private void aeterna$added(String player, PlayerTeam team, CallbackInfoReturnable<Boolean> cir) {
      if (this.aeterna$client()) {
         NameInputEpochs.teamChanged();
      }
   }

   @Inject(method = "removePlayerFromTeam(Ljava/lang/String;Lnet/minecraft/world/scores/PlayerTeam;)V", at = @At("RETURN"))
   private void aeterna$removed(String player, PlayerTeam team, CallbackInfo ci) {
      if (this.aeterna$client()) {
         NameInputEpochs.teamChanged();
      }
   }

   @Inject(method = "removePlayerTeam", at = @At("RETURN"))
   private void aeterna$teamRemoved(PlayerTeam team, CallbackInfo ci) {
      if (this.aeterna$client()) {
         NameInputEpochs.teamChanged();
      }
   }
}
