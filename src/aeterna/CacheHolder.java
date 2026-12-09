package io.github.aeterna;

import io.github.aeterna.residency.EntityResident;
import org.jspecify.annotations.Nullable;

public interface CacheHolder {
   RenderStateCache.@Nullable Entry aeterna$entry();

   void aeterna$setEntry(RenderStateCache.@Nullable Entry entry);

   void aeterna$clearEntryOnly();

   @Nullable EntityResident aeterna$resident();

   void aeterna$setResident(@Nullable EntityResident resident);

   byte aeterna$sharedFlags();

   io.github.aeterna.culling.@org.jspecify.annotations.Nullable EntityVisState aeterna$visState();

   void aeterna$setVisState(io.github.aeterna.culling.EntityVisState state);

   void aeterna$setSharedFlags(byte flags);

   boolean aeterna$customNameVisible();

   void aeterna$setCustomNameVisible(boolean visible);

   boolean aeterna$hasCustomName();

   void aeterna$setHasCustomName(boolean has);

   boolean aeterna$starredKnown();

   boolean aeterna$starred();

   void aeterna$setStarred(boolean starred);

   long aeterna$losTick();

   int aeterna$losGeoEpoch();

   boolean aeterna$losVisible();

   boolean aeterna$losFastSameTick(long tick, int geoEpoch);

   boolean aeterna$losStillValid(long tick, int geoEpoch, double ex, double ey, double ez, double cx, double cy, double cz);

   void aeterna$setLos(long tick, int geoEpoch, boolean visible, double ex, double ey, double ez, double cx, double cy, double cz);

   long aeterna$nametagLosTick();

   int aeterna$nametagLosState();

   void aeterna$setNametagLos(long tick, int state);

   boolean aeterna$upsideDownKnown();

   boolean aeterna$upsideDown();

   void aeterna$setUpsideDown(boolean upsideDown);

   void aeterna$clearUpsideDown();

   long aeterna$ecHideTick();

   int aeterna$ecHideConfigHash();

   boolean aeterna$ecHidden();

   void aeterna$setEcHide(long tick, int configHash, boolean hidden);

   void aeterna$clearEcHide();
}
