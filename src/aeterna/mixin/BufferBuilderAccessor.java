package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(BufferBuilder.class)
public interface BufferBuilderAccessor {
   @Accessor("buffer")
   ByteBufferBuilder aeterna$buffer();

   @Accessor("format")
   VertexFormat aeterna$format();

   @Accessor("vertexSize")
   int aeterna$vertexSize();

   @Accessor("vertices")
   int aeterna$vertices();

   @Accessor("vertices")
   void aeterna$setVertices(int vertices);

   @Accessor("vertexPointer")
   long aeterna$vertexPointer();

   @Accessor("vertexPointer")
   void aeterna$setVertexPointer(long vertexPointer);

   @Accessor("elementsToFill")
   int aeterna$elementsToFill();

   @Accessor("elementsToFill")
   void aeterna$setElementsToFill(int elementsToFill);

   @Accessor("building")
   boolean aeterna$building();
}
