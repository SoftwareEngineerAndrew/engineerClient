package io.github.aeterna.culling;

import org.jspecify.annotations.Nullable;

/** EntityRenderer: its class's EntityCullPredicate.Profile, resolved once per renderer instance (renderers are rebuilt on reload). */
public interface CullProfileHolder {
   @Nullable Object aeterna$cullProfile();

   void aeterna$setCullProfile(Object profile);
}
