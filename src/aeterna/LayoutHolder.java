package io.github.aeterna;

public interface LayoutHolder {
   Object aeterna$layoutSlot();

   void aeterna$setLayoutSlot(Object var1);

   /** TextLayoutCache cached a width covering this component: from now on an in-place edit bumps its width epoch. */
   void aeterna$markObserved();
}
