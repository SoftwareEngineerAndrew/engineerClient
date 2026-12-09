package io.github.aeterna.terrain;

/**
 * Audit P1 (direct encoding): what TerrainMdiRenderer needs from one of Sodium's VKIndirectDrawBatch objects, implemented by
 * SodiumIndirectBatchMixin. Render thread only (Sodium fills, prepares and draws batches there).
 *  - commands / ringOffset: the batch's own command array and where its prepare() copied it into Sodium's indirect ring;
 *  - stamp: the firstInstance currently written into commands [0, stampedCount) (0 = Sodium's own value);
 *  - preparedEpoch: TerrainMdiRenderer's prepare() epoch when Sodium last copied this batch into its ring (stale = do not draw it).
 */
public interface TerrainIndirectBatch {
   long aeterna$commands();

   long aeterna$ringOffset();

   int aeterna$stamp();

   int aeterna$stampedCount();

   void aeterna$setStamp(int stamp, int stampedCount);

   long aeterna$preparedEpoch();

   void aeterna$setPreparedEpoch(long epoch);
}
