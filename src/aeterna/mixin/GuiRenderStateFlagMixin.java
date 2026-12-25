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

   @Unique
   private boolean aeterna$spanOpen;

   @Unique
   private final int[] aeterna$span = new int[7];

   @Unique
   private int aeterna$watchCount;

   @Unique
   private int @Nullable [] aeterna$watches;

   @Unique
   private boolean aeterna$watchConflict;

   @Unique
   private @Nullable GuiContentHasher aeterna$liveHasher;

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

   @Override
   public void aeterna$beginSpan() {
      int[] s = this.aeterna$span;
      s[0] = Integer.MAX_VALUE;
      s[1] = Integer.MAX_VALUE;
      s[2] = Integer.MIN_VALUE;
      s[3] = Integer.MIN_VALUE;
      s[4] = 0;
      s[5] = 0;
      s[6] = 1;
      this.aeterna$spanOpen = true;
   }

   @Override
   public void aeterna$endSpan(int[] out) {
      this.aeterna$spanOpen = false;
      System.arraycopy(this.aeterna$span, 0, out, 0, 7);
   }

   @Override
   public void aeterna$watch(int l, int t, int r, int b) {
      int[] w = this.aeterna$watches;
      int n = this.aeterna$watchCount;
      if (w == null || w.length < (n + 1) * 4) {
         w = w == null ? new int[64] : java.util.Arrays.copyOf(w, w.length * 2);
         this.aeterna$watches = w;
      }
      w[n * 4] = l;
      w[n * 4 + 1] = t;
      w[n * 4 + 2] = r;
      w[n * 4 + 3] = b;
      this.aeterna$watchCount = n + 1;
   }

   @Override
   public boolean aeterna$watchConflict() {
      return this.aeterna$watchConflict;
   }

   @Override
   public void aeterna$setLiveHasher(@Nullable GuiContentHasher hasher) {
      this.aeterna$liveHasher = hasher;
   }

   @Unique
   private void aeterna$track(@Nullable ScreenRectangle rect, ScreenArea area) {
      if (this.aeterna$spanOpen) {
         int[] s = this.aeterna$span;
         s[6] = 0;
         if (rect == null) {
            s[5] = 1;
         } else {
            s[0] = Math.min(s[0], rect.left());
            s[1] = Math.min(s[1], rect.top());
            s[2] = Math.max(s[2], rect.right());
            s[3] = Math.max(s[3], rect.bottom());
         }
         if (area instanceof GuiItemRenderState item && item.itemStackRenderState() != null && item.itemStackRenderState().isAnimated()) {
            s[4]++;
         }
      }
      if (this.aeterna$watchCount > 0 && this.aeterna$hashing && !this.aeterna$watchConflict) {
         if (rect == null) {
            this.aeterna$watchConflict = true;
            return;
         }
         int[] w = this.aeterna$watches;
         int l = rect.left();
         int t = rect.top();
         int r = rect.right();
         int b = rect.bottom();
         for (int i = 0, n = this.aeterna$watchCount * 4; i < n; i += 4) {
            if (l < w[i + 2] && w[i] < r && t < w[i + 3] && w[i + 1] < b) {
               this.aeterna$watchConflict = true;
               return;
            }
         }
      }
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
      ScreenRectangle bounds = area.bounds();
      this.aeterna$recordBounds(bounds);
      if (this.aeterna$spanOpen || this.aeterna$watchCount > 0) {
         this.aeterna$track(bounds, area);
      }
      if (this.aeterna$hashing) {
         this.aeterna$hasher.add(area, this.strata.size());
         // Q17: only the capture state hashes, so this is exactly a vanilla layer capture's elements
         if (io.github.aeterna.gui.HudUnitRegions.attributing()) {
            io.github.aeterna.gui.HudUnitRegions.add(bounds, area, this.strata.size());
         }
      }
      if (this.aeterna$liveHasher != null) {
         this.aeterna$liveHasher.add(area, this.strata.size());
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
      ScreenRectangle bounds = element.bounds();
      this.aeterna$recordBounds(bounds);
      if (this.aeterna$spanOpen || this.aeterna$watchCount > 0) {
         this.aeterna$track(bounds, element);
      }
      if (this.aeterna$hashing) {
         this.aeterna$hasher.addDirect(element, this.strata.size());
         if (io.github.aeterna.gui.HudUnitRegions.attributing()) {
            io.github.aeterna.gui.HudUnitRegions.addDirect(bounds, element, this.strata.size());
         }
      }
      if (this.aeterna$liveHasher != null) {
         this.aeterna$liveHasher.addDirect(element, this.strata.size());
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
      this.aeterna$spanOpen = false;
      this.aeterna$watchCount = 0;
      this.aeterna$watchConflict = false;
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
