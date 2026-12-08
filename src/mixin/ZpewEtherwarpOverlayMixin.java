package com.engineerclient.mixin;
import com.adm.features.impl.render.Etherwarp; import com.engineerclient.misc.Zpew; import net.minecraft.world.phys.Vec3; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
@Mixin(value = Etherwarp.class, remap = false)
public abstract class ZpewEtherwarpOverlayMixin {
@ModifyVariable(method = "getEtherPos", at = @At("HEAD"), argsOnly = true) private Vec3 ec$zpewEtherFrom(Vec3 position) { try { Vec3 camera = Zpew.cameraPos(); return camera != null ? camera : position; } catch (Throwable ignored) { return position; }
}
}
