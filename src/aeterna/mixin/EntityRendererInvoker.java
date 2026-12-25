package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(EntityRenderer.class)
public interface EntityRendererInvoker {
   @Invoker("getNameTag")
   Component aeterna$getNameTag(Entity var1);

   @Invoker("shouldShowName")
   boolean aeterna$shouldShowName(Entity var1, double var2);

   @Invoker("extractNameTags")
   void aeterna$extractNameTags(Entity var1, EntityRenderState var2, float var3);

   @Invoker("submitNameDisplay")
   void aeterna$submitNameDisplay(EntityRenderState var1, PoseStack var2, SubmitNodeCollector var3, CameraRenderState var4);

   @Invoker("extractShadow")
   void aeterna$extractShadow(EntityRenderState var1, Minecraft var2, Level var3);

   @Invoker("getBoundingBoxForCulling")
   AABB aeterna$getBoundingBoxForCulling(Entity var1, float var2);

   @Invoker("affectedByCulling")
   boolean aeterna$affectedByCulling(Entity var1);

   @Invoker("extractRenderState")
   void aeterna$extractRenderState(Entity var1, EntityRenderState var2, float var3);

   @Invoker("finalizeRenderState")
   void aeterna$finalizeRenderState(Entity var1, EntityRenderState var2);
}
