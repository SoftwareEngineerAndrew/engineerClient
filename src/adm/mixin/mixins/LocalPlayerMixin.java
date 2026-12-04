package com.adm.mixin.mixins;

import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.player.Input;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardInput.class)
public abstract class LocalPlayerMixin extends ClientInput {

    @Inject(method = "tick", at = @At("TAIL"))
    private void autoSprint(CallbackInfo ci) {
        if (!this.keyPresses.sprint()
            && net.minecraft.client.Minecraft.getInstance().gui.screen() == null
            && com.engineerclient.misc.RandomStuff.INSTANCE.sprints()
        ) {
            Input k = this.keyPresses;
            this.keyPresses = new Input(k.forward(), k.backward(), k.left(), k.right(), k.jump(), k.shift(), true);
        }
    }
}
