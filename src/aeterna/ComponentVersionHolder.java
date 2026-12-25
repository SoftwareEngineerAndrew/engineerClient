package io.github.aeterna;

import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;

public interface ComponentVersionHolder {
   int aeterna$componentVersion();

   Reference2ObjectMap<DataComponentType<?>, Object> aeterna$patchMap();

   DataComponentMap aeterna$prototypeMap();
}
