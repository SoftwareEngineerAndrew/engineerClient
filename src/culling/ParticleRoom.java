package com.engineerclient.culling;

// Implemented on Particle by ParticleRoomMixin: tile spans (TileRule.boxSpan) of the block range from the previous to the
// current tick position on each axis (the quad draws between them), cached on the raw position bits.
public interface ParticleRoom {
    int ec$spanX();

    int ec$spanZ();

    double ec$x();

    double ec$y();

    double ec$z();
}
