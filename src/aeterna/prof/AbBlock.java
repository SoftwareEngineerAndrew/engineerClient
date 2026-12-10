package io.github.aeterna.prof;

/**
 * One A/B block: the forced on/off state of every factor (as assigned, before nested coding) and the per-frame means of every
 * metric over its counted (post-settle) frames. w = counted milliseconds (the fit weight). m entries are NaN when unmeasured
 * (e.g. no GPU harvest). seg = slow segment (slow factors are constant inside one; the cluster of the robust SE). segFlip =
 * a slow factor changed state when this block's segment began. sinceSlowMs = block start minus the last slow flip (NaN
 * before the first), for checking that Tunables.abSlowSettleMs covers the transient. taint = why the block is not either arm's
 * cost (null when clean), e.g. "terrainTripwire": a failed MDI pass fell back to Sodium inside it. Tainted blocks never enter a fit.
 */
record AbBlock(int index, double tMs, int ctx, String ctxKey, boolean focused, @org.jspecify.annotations.Nullable String taint, int frames, int settleFrames, double w, boolean[] on,
   double[] m, double[] cov, int seg, boolean segFlip, double sinceSlowMs) {}
