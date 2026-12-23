package adm.mixin;

import adm.features.screens.HypixelPack;
import com.google.common.collect.ImmutableMap;
import net.minecraft.client.resources.ClientPackSource;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.RepositorySource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

@Mixin(PackRepository.class)
public class PackRepositoryMixin {
    @Shadow @Final private Set<RepositorySource> sources;

    @Inject(method = "discoverAvailable", at = @At("RETURN"), cancellable = true)
    private void adm$addHypixelIconsPack(CallbackInfoReturnable<Map<String, Pack>> cir) {
        boolean isClient = false;
        for (RepositorySource src : this.sources) {
            if (src instanceof ClientPackSource) {
                isClient = true;
                break;
            }
        }
        if (!isClient) return;
        Pack icons = HypixelPack.buildIconsPack();
        if (icons == null) return;
        Map<String, Pack> current = cir.getReturnValue();
        if (current.containsKey(icons.getId())) return;
        Map<String, Pack> updated = new TreeMap<>(current);
        updated.put(icons.getId(), icons);
        cir.setReturnValue(ImmutableMap.copyOf(updated));
    }
}
