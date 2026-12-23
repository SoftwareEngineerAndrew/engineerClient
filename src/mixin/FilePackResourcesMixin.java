package adm.mixin;

import adm.features.screens.FastZip;
import adm.features.screens.FastZipHolder;
import adm.features.screens.FastZipPack;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.IoSupplier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Set;

@Mixin(FilePackResources.class)
public abstract class FilePackResourcesMixin implements FastZipPack {
    @Unique private static final Field ADM_ZIP_ACCESS_FIELD;
    static {
        Field f = null;
        try {
            for (Field cand : FilePackResources.class.getDeclaredFields()) {
                if (cand.getType().getName().endsWith("SharedZipFileAccess")) {
                    cand.setAccessible(true);
                    f = cand;
                    break;
                }
            }
        } catch (Throwable ignored) {}
        ADM_ZIP_ACCESS_FIELD = f;
    }

    @Shadow @Final private String prefix;
    @Shadow private String addPrefix(String path) { throw new AssertionError(); }

    @Unique private FastZipHolder adm$holder;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void adm$captureHolder(CallbackInfo ci) {
        if (ADM_ZIP_ACCESS_FIELD == null) return;
        try {
            Object acc = ADM_ZIP_ACCESS_FIELD.get(this);
            if (acc instanceof FastZipHolder h) this.adm$holder = h;
        } catch (Throwable ignored) {}
    }

    @Override
    public FastZip adm$fastZip() {
        return this.adm$holder != null ? this.adm$holder.adm$fastZip() : null;
    }

    @Override
    public String adm$prefix() {
        return this.prefix;
    }

    @Inject(method = "getResource(Ljava/lang/String;)Lnet/minecraft/server/packs/resources/IoSupplier;", at = @At("HEAD"), cancellable = true)
    private void adm$fastGetResource(String path, CallbackInfoReturnable<IoSupplier<InputStream>> cir) {
        FastZip z = this.adm$fastZip();
        if (z == null) return;
        FastZip.Entry entry = z.get(this.addPrefix(path));
        cir.setReturnValue(entry != null ? z.supplier(entry) : null);
    }

    @Inject(method = "getNamespaces", at = @At("HEAD"), cancellable = true)
    private void adm$fastGetNamespaces(PackType type, CallbackInfoReturnable<Set<String>> cir) {
        FastZip z = this.adm$fastZip();
        if (z == null) return;
        cir.setReturnValue(z.namespaces(type, this.prefix));
    }

    @Inject(method = "listResources", at = @At("HEAD"), cancellable = true)
    private void adm$fastListResources(PackType type, String namespace, String path, PackResources.ResourceOutput out, CallbackInfo ci) {
        FastZip z = this.adm$fastZip();
        if (z == null) return;
        ci.cancel();
        String base = this.addPrefix(type.getDirectory() + "/" + namespace + "/");
        String search = base + path + "/";
        int baseLen = base.length();
        String[] names = z.getSortedNames();
        FastZip.Entry[] entries = z.getSortedEntries();
        int idx = java.util.Arrays.binarySearch(names, search);
        if (idx < 0) idx = -(idx + 1);
        while (idx < names.length && names[idx].startsWith(search)) {
            String rel = names[idx].substring(baseLen);
            Identifier id = Identifier.tryBuild(namespace, rel);
            if (id != null) out.accept(id, z.supplier(entries[idx]));
            idx++;
        }
    }
}
