package io.github.aeterna.mixin;

import java.util.Map;
import net.minecraft.world.item.ItemCooldowns;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Hotbar fingerprint: per-stack cooldown lookups only while any cooldown exists (map is the ground truth; 26.3 field
// "private final Map<Identifier, ItemCooldowns$CooldownInstance> cooldowns", verified with javap).
@Mixin(ItemCooldowns.class)
public interface ItemCooldownsAccessor {
   @Accessor("cooldowns")
   Map<?, ?> aeterna$cooldowns();
}
