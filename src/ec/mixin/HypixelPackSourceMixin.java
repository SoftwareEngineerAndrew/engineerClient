package com.engineerclient.mixin;

import com.engineerclient.render.HypixelPack;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.repository.RepositorySource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.Arrays;

@Mixin(Minecraft.class)
public abstract class HypixelPackSourceMixin {

    @ModifyArg(method = "<init>", index = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/packs/repository/PackRepository;<init>([Lnet/minecraft/server/packs/repository/RepositorySource;)V"))
    private RepositorySource[] ec$hypixelPack(RepositorySource[] sources) {
        RepositorySource[] out = Arrays.copyOf(sources, sources.length + 1);
        out[sources.length] = HypixelPack::loadPacks;
        return out;
    }
}
