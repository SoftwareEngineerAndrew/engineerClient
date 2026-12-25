package com.engineerclient.performance;

import net.fabricmc.loader.api.FabricLoader;

// Iris shadow pass check; IrisApi is only touched when Iris is installed.
final class IrisShadow {
   private IrisShadow() {}

   static final boolean PRESENT = FabricLoader.getInstance().isModLoaded("iris");

   static boolean active() {
      return net.irisshaders.iris.api.v0.IrisApi.getInstance().isRenderingShadowPass();
   }
}
