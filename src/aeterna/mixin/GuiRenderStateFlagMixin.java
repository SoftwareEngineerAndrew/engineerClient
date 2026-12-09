package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.gui.GuiContentHasher;
import io.github.aeterna.gui.GuiRenderStateFlag;
import io.github.aeterna.gui.GuiTileMask;
import java.util.List;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.client.renderer.state.gui.ScreenArea;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * O(1) accepted-elements state, tight GUI-coordinate bounding box and (capture states only) a running content hash on
 * GuiRenderState, so empty layers skip flushes, unchanged captures skip the GPU flush and composite, and retained HUD
 * blits skip transparent fullscreen overdraw.
 *
 * Every hook is a zero-alloc pass-through (no CallbackInfo): this runs for every element of the live GUI state too.
 * addItem/addText/addGuiElement/addPicturesInPictureState all funnel through findAppropriateNode, whose return value says
 * whether vanilla accepted the element (null bounds = dropped), so one @ModifyReturnValue there sees exactly the queued
 * elements in submission order.
 */
@Mixin(GuiRenderState.class)
abstract class GuiRenderStateFlagMixin implements GuiRenderStateFlag {
   @Shadow
   @Final
   private List<?> strata;

   @Shadow
   private int firstStratumAfterBlur;

   @Unique
   private boolean aeterna$hasSubmitted;

   @Unique
   private boolean aeterna$hasUnbounded;

   @Unique
   private int aeterna$minX = Integer.MAX_VALUE;

   @Unique
   private int aeterna$minY = Integer.MAX_VALUE;

   @Unique
   private int aeterna$maxX = Integer.MIN_VALUE;

   @Unique
   private int aeterna$maxY = Integer.MIN_VALUE;

   // null on every state that never opted in (the live GUI state): one field read per element there
   @Unique
   private @Nullable GuiContentHasher aeterna$hasher;

   @Unique
   private boolean aeterna$hashing;

   // Tile occupancy (GuiTileMask) of states that opted into hashing (retained HUD captures), geometry fixed at reset.
   @Unique
   private long @Nullable [] aeterna$tiles;

   @Unique
   private int aeterna$tileSize = 8;

   @Unique
   private int aeterna$tileCols;

   @Unique
   private int aeterna$tileRows;

   @Unique
   private int aeterna$tileWords;

   @Unique
   private boolean aeterna$tilesMarked;

   // Tripwire: add* calls vs findAppropriateNode returns since the last reset. Another mod rerouting an add* past
   // findAppropriateNode would hide elements from the accepted-element hook; then the state counts as submitted,
   // unbounded and volatile (= the pre-hash behaviour) instead of silently dropping a layer's content.
   @Unique
   private int aeterna$adds;

   @Unique
   private int aeterna$finds;

   @Override
   public boolean aeterna$hasSubmittedElements() {
      return this.aeterna$hasSubmitted || this.aeterna$adds > this.aeterna$finds;
   }

   @Override
   public int aeterna$unhookedAdds() {
      return this.aeterna$adds - this.aeterna$finds;
   }

   @Override
   public boolean aeterna$hasTightBounds() {
      return this.aeterna$hasSubmitted
         && this.aeterna$adds <= this.aeterna$finds
         && !this.aeterna$hasUnbounded
         && this.aeterna$minX < this.aeterna$maxX
         && this.aeterna$minY < this.aeterna$maxY;
   }

   @Override
   public int aeterna$minX() {
      return this.aeterna$minX;
   }

   @Override
   public int aeterna$minY() {
      return this.aeterna$minY;
   }

   @Override
   public int aeterna$maxX() {
      return this.aeterna$maxX;
   }

   @Override
   public int aeterna$maxY() {
      return this.aeterna$maxY;
   }

   @Override
   public void aeterna$setContentHashing(boolean on) {
      if (on) {
         if (this.aeterna$hasher == null) {
            this.aeterna$hasher = new GuiContentHasher();
         }
         if (!this.aeterna$hashing) {
            this.aeterna$hasher.begin();
         }
      }
      this.aeterna$hashing = on;
   }

   @Override
   public @Nullable GuiContentHasher aeterna$contentHasher() {
      return this.aeterna$hasher;
   }

   @Override
   public long @Nullable [] aeterna$tileMask() {
      return this.aeterna$tilesMarked ? this.aeterna$tiles : null;
   }

   @Override
   public int aeterna$tileSize() {
      return this.aeterna$tileSize;
   }

   @Override
   public int aeterna$tileCols() {
      return this.aeterna$tileCols;
   }

   @Override
   public int aeterna$tileRows() {
      return this.aeterna$tileRows;
   }

   @Override
   public int aeterna$tileWords() {
      return this.aeterna$tileWords;
   }

   @Override
   public boolean aeterna$blurRequested() {
      return this.firstStratumAfterBlur != Integer.MAX_VALUE;
   }

   @Unique
   private void aeterna$recordBounds(@Nullable ScreenRectangle rect) {
      if (rect == null) {
         this.aeterna$hasUnbounded = true;
         return;
      }
      int l = rect.left();
      int t = rect.top();
      int r = rect.right();
      int b = rect.bottom();
      if (l < r && t < b) {
         if (l < this.aeterna$minX) {
            this.aeterna$minX = l;
         }
         if (t < this.aeterna$minY) {
            this.aeterna$minY = t;
         }
         if (r > this.aeterna$maxX) {
            this.aeterna$maxX = r;
         }
         if (b > this.aeterna$maxY) {
            this.aeterna$maxY = b;
         }
         if (this.aeterna$hasher != null && GuiTileMask.enabled) {
            this.aeterna$markTiles(l, t, r, b);
         }
      }
   }

   @Unique
   private void aeterna$markTiles(int l, int t, int r, int b) {
      long[] tiles = this.aeterna$tiles;
      int len = this.aeterna$tileRows * this.aeterna$tileWords;
      if (tiles == null || tiles.length < len) {
         // first capture / bigger GUI: the only allocation (grid grows, never per element)
         tiles = new long[Math.max(len, 1)];
         this.aeterna$tiles = tiles;
      }
      GuiTileMask.mark(tiles, this.aeterna$tileSize, this.aeterna$tileCols, this.aeterna$tileRows, this.aeterna$tileWords, l, t, r, b);
      this.aeterna$tilesMarked = true;
   }

   @ModifyReturnValue(method = "findAppropriateNode", at = @At("RETURN"))
   private boolean aeterna$recordAccepted(boolean accepted, @Local(argsOnly = true) ScreenArea area) {
      if (this.aeterna$hasher == null && !GuiContentHasher.tracking) {
         return accepted;
      }
      this.aeterna$finds++;
      if (!accepted) {
         return false;
      }
      this.aeterna$hasSubmitted = true;
      this.aeterna$recordBounds(area.bounds());
      if (this.aeterna$hashing) {
         this.aeterna$hasher.add(area, this.strata.size());
      }
      return true;
   }

   @ModifyVariable(method = "addItem", at = @At("HEAD"), argsOnly = true)
   private GuiItemRenderState aeterna$countAddItem(GuiItemRenderState item) {
      this.aeterna$countAdd();
      return item;
   }

   @ModifyVariable(method = "addText", at = @At("HEAD"), argsOnly = true)
   private GuiTextRenderState aeterna$countAddText(GuiTextRenderState text) {
      this.aeterna$countAdd();
      return text;
   }

   @ModifyVariable(method = "addGuiElement", at = @At("HEAD"), argsOnly = true)
   private GuiElementRenderState aeterna$countAddElement(GuiElementRenderState element) {
      this.aeterna$countAdd();
      return element;
   }

   @ModifyVariable(method = "addPicturesInPictureState", at = @At("HEAD"), argsOnly = true)
   private PictureInPictureRenderState aeterna$countAddPip(PictureInPictureRenderState pip) {
      this.aeterna$countAdd();
      return pip;
   }

   @Unique
   private void aeterna$countAdd() {
      if (this.aeterna$hasher != null || GuiContentHasher.tracking) {
         this.aeterna$adds++;
      }
   }

   // direct adds bypass findAppropriateNode (vanilla: glyphs/blits during GuiRenderer.prepare, after captures are hashed)
   @ModifyVariable(method = "addBlitToCurrentLayer", at = @At("HEAD"), argsOnly = true)
   private BlitRenderState aeterna$markDirectBlit(BlitRenderState blit) {
      this.aeterna$markDirect(blit);
      return blit;
   }

   @ModifyVariable(method = "addGlyphToCurrentLayer", at = @At("HEAD"), argsOnly = true)
   private GuiElementRenderState aeterna$markDirectGlyph(GuiElementRenderState glyph) {
      this.aeterna$markDirect(glyph);
      return glyph;
   }

   @Unique
   private void aeterna$markDirect(@Nullable GuiElementRenderState element) {
      if (this.aeterna$hasher == null && !GuiContentHasher.tracking) {
         return;
      }
      this.aeterna$hasSubmitted = true;
      if (element == null) {
         return;
      }
      this.aeterna$recordBounds(element.bounds());
      if (this.aeterna$hashing) {
         this.aeterna$hasher.addDirect(element, this.strata.size());
      }
   }

   // reset() stores Integer.MAX_VALUE into firstStratumAfterBlur exactly once (pinned by HudContentHashTest): zero-alloc
   // stand-in for a HEAD inject
   @ModifyConstant(method = "reset", constant = @Constant(intValue = Integer.MAX_VALUE))
   private int aeterna$clearSubmitted(int noBlur) {
      this.aeterna$hasSubmitted = false;
      this.aeterna$hasUnbounded = false;
      this.aeterna$adds = 0;
      this.aeterna$finds = 0;
      this.aeterna$minX = Integer.MAX_VALUE;
      this.aeterna$minY = Integer.MAX_VALUE;
      this.aeterna$maxX = Integer.MIN_VALUE;
      this.aeterna$maxY = Integer.MIN_VALUE;
      if (this.aeterna$tilesMarked && this.aeterna$tiles != null) {
         GuiTileMask.clear(this.aeterna$tiles, this.aeterna$tileRows * this.aeterna$tileWords);
      }
      this.aeterna$tilesMarked = false;
      this.aeterna$tileSize = GuiTileMask.tile;
      this.aeterna$tileCols = GuiTileMask.cols;
      this.aeterna$tileRows = GuiTileMask.rows;
      this.aeterna$tileWords = GuiTileMask.words;
      if (this.aeterna$hashing) {
         this.aeterna$hasher.begin();
      }
      return noBlur;
   }
}
