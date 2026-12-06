package io.github.aeterna.gui;

/**
 * Tracks whether any GUI elements were submitted into a GuiRenderState since the last reset.
 * Allows RetainedHudCache to skip GPU target allocation, clears, and flushes for empty layers.
 */
public interface GuiRenderStateFlag {
   boolean aeterna$hasSubmittedElements();
}
