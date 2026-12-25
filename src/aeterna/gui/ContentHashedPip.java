package io.github.aeterna.gui;

// A picture-in-picture state whose renderer re-renders its texture exactly when this hash changes (its textureIsReadyToBlit
// is state equality): the texture is a pure function of the hash, so a capture holding it is content-hashed (hash + position,
// pose, scissor) instead of volatile. Zero-alloc.
public interface ContentHashedPip {
   long pipContentHash();
}
