package io.github.aeterna.gui;

/**
 * Tracks whether any GUI elements were submitted into a GuiRenderState since the last reset,
 * along with the tight axis-aligned GUI-coordinate bounding box when all elements are bounded.
 */
public interface GuiRenderStateFlag {
   boolean aeterna$hasSubmittedElements();

   boolean aeterna$hasTightBounds();

   int aeterna$minX();

   int aeterna$minY();

   int aeterna$maxX();

   int aeterna$maxY();
}
