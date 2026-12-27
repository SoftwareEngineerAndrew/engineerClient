package adm.mixin;

import adm.features.screens.FastZip;
import adm.features.screens.FastZipHolder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;

@Mixin(targets = "net.minecraft.server.packs.FilePackResources$SharedZipFileAccess")
public class SharedZipFileAccessMixin implements FastZipHolder {
    @Shadow @Final private File file;
    @Shadow private boolean failedToLoad;

    @Unique private volatile FastZip adm$fastZip;
    @Unique private volatile boolean adm$tried;

    @Override
    public FastZip adm$fastZip() {
        if (this.failedToLoad) return null;
        if (!this.adm$tried) {
            synchronized (this) {
                if (!this.adm$tried) {
                    this.adm$fastZip = FastZip.open(this.file);
                    this.adm$tried = true;
                }
            }
        }
        return this.adm$fastZip;
    }

    @Inject(method = "close", at = @At("TAIL"))
    private void adm$closeFastZip(CallbackInfo ci) {
        FastZip z;
        synchronized (this) {
            z = this.adm$fastZip;
            this.adm$fastZip = null;
            this.adm$tried = false;
        }
        if (z != null) z.close();
    }
}
