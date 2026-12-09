package com.engineerclient.mixin;

import com.engineerclient.render.PackDisabler;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.FallbackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

// ShaderManager loads shaders via listResources("shaders"); top pack's copy replaced by the highest non-Hypixel one
@Mixin(FallbackResourceManager.class)
public abstract class TextShaderMixin {

    @Shadow
    public abstract List<Resource> getResourceStack(Identifier location);

    @Inject(method = "listResources", at = @At("RETURN"), cancellable = true)
    private void ec$packDisabler(String directory, net.minecraft.server.packs.resources.ResourceManager.Selector selector, CallbackInfoReturnable<Map<Identifier, Resource>> cir) {
        Map<Identifier, Resource> map = cir.getReturnValue();
        Map<Identifier, Resource> out = null;
        for (Map.Entry<Identifier, Resource> e : map.entrySet()) {
            if (!PackDisabler.hidesShader(e.getKey()) || !PackDisabler.fromHypixel(e.getValue())) continue;
            if (out == null) out = new HashMap<>(map);
            Resource keep = null;
            for (Resource r : getResourceStack(e.getKey())) if (!PackDisabler.fromHypixel(r)) keep = r;
            if (keep == null) out.remove(e.getKey());
            else out.put(e.getKey(), keep);
        }
        if (out != null) cir.setReturnValue(out);
    }
}
