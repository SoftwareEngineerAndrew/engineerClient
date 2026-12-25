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

   void aeterna$setLos(long tick, int geoEpoch, boolean visible, double ex, double ey, double ez, double cx, double cy, double cz);

   boolean aeterna$upsideDownKnown();

   boolean aeterna$upsideDown();

   void aeterna$setUpsideDown(boolean upsideDown);

   void aeterna$clearUpsideDown();

   long aeterna$ecHideTick();

   int aeterna$ecHideConfigHash();

   boolean aeterna$ecHidden();

   void aeterna$setEcHide(long tick, int configHash, boolean hidden);

   void aeterna$clearEcHide();

   // isInvisibleTo(local player) for the hide epoch in aeterna$invisibleToKey (spectator, teams, flags: all packet-driven)
   // SpatialVisibilityCache frame in which the exact predicate found this entity visible (vanilla's re-test skipped)
   int aeterna$visibleStamp();

   void aeterna$setVisibleStamp(int frame);

   long aeterna$invisibleToKey();

   boolean aeterna$invisibleTo();

   void aeterna$setInvisibleTo(long key, boolean invisible);
}
