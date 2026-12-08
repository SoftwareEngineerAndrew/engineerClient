package com.engineerclient.mixin;
import com.engineerclient.dungeon.SecretCounter; import com.engineerclient.misc.ScoreboardLines; import com.engineerclient.render.*; import com.engineerclient.terminals.TermTitles;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue; import com.llamalad7.mixinextras.injector.v2.WrapWithCondition; import com.llamalad7.mixinextras.injector.wrapoperation.*; import io.github.aeterna.*;
import io.github.aeterna.gui.RetainedHudCache; import java.util.*; import net.minecraft.client.*; import net.minecraft.client.gui.*; import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.numbers.*; import net.minecraft.util.FormattedCharSequence; import net.minecraft.world.entity.Entity; import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack; import net.minecraft.world.scores.*; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Hud.class)
public abstract class HudMixin {
@Shadow @Final private Minecraft minecraft; @Shadow @Final private static Comparator<PlayerScoreEntry> SCORE_DISPLAY_ORDER; @Shadow public abstract Font getFont(); @Unique private Objective aeterna$cachedObjective;
@Unique private Scoreboard aeterna$cachedScoreboard; @Unique private Font aeterna$cachedFont; @Unique private int aeterna$cachedVersion = -1, aeterna$cachedSettings = -1, aeterna$cachedEpoch = -1; @Unique private Component aeterna$cachedRawTitle;
@Unique private NumberFormat aeterna$cachedNumberFormat; @Unique private PreparedSidebar aeterna$cachedSidebar; @Unique private record PreparedRow(FormattedCharSequence nameVisual, int nameWidth, FormattedCharSequence scoreVisual, int scoreWidth) {}
@Unique private record PreparedSidebar(FormattedCharSequence titleVisual, int titleWidth, int maxWidth, PreparedRow[] rows) {} @Inject(method = "extractPortalOverlay", at = @At("HEAD"), cancellable = true)
private void ec$hidePortalOverlay(GuiGraphicsExtractor graphics, float alpha, CallbackInfo ci) { if (Visibility.hidesPortalOverlay()) ci.cancel(); }
@Inject(method = "extractRenderState", at = @At("HEAD")) private void ec$tintBeforeHud(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, CallbackInfo ci) { Visibility.INSTANCE.drawDarkMode(graphics, false); }
@Inject(method = "extractRenderState", at = @At("TAIL")) private void ec$tintAfterHud(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, CallbackInfo ci) { Visibility.INSTANCE.drawDarkMode(graphics, true); }
@Inject(method = "extractSelectedItemName", at = @At("HEAD"), cancellable = true) private void ec$hideSelectedItemName(GuiGraphicsExtractor graphics, CallbackInfo ci) { if (Visibility.INSTANCE.hidesItemNames()) ci.cancel(); }
@Inject(method = "extractSlot", at = @At("HEAD")) private void ec$rarity(GuiGraphicsExtractor graphics, int x, int y, DeltaTracker deltaTracker, Player player, ItemStack stack, int seed, CallbackInfo ci) { Visibility.drawRarity(graphics, stack, x, y, true); }
@WrapWithCondition(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractEffects(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
private boolean ec$effects(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta) { return Visibility.drawsEffectHud(); }
@WrapWithCondition(method = "extractCameraOverlays", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractVignette(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/Entity;)V"))
private boolean ec$vignette(Hud self, GuiGraphicsExtractor graphics, Entity camera) { return Visibility.drawsVignette(); }
@ModifyExpressionValue(method = "displayScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getBackgroundColor(F)I", ordinal = 0)) private int ec$sidebarBody(int color) { return Visibility.sidebarBack(color, false); }
@ModifyExpressionValue(method = "displayScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getBackgroundColor(F)I", ordinal = 1)) private int ec$sidebarTitle(int color) { return Visibility.sidebarBack(color, true); }
@ModifyArg(method = "displayScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)V"), index = 5)
private boolean ec$sidebarShadow(boolean shadow) { return Visibility.sidebarShadow(shadow); }
@ModifyVariable(method = "setOverlayMessage", at = @At("HEAD"), argsOnly = true) private Component ec$secretCounter(Component message) { return SecretCounter.overlay(message); }
@Inject(method = "setTitle", at = @At("HEAD"), cancellable = true) private void ec$title(Component title, CallbackInfo ci) { if (TermTitles.intercept(title)) ci.cancel(); }
@Inject(method = "setSubtitle", at = @At("HEAD"), cancellable = true) private void ec$subtitle(Component subtitle, CallbackInfo ci) { if (TermTitles.intercept(subtitle)) ci.cancel(); }
@Redirect(method = "displayScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/scores/Scoreboard;listPlayerScores(Lnet/minecraft/world/scores/Objective;)Ljava/util/Collection;"))
private Collection<PlayerScoreEntry> ec$hideSidebarLines(Scoreboard scoreboard, Objective objective) { try { return ScoreboardLines.INSTANCE.visibleEntries(scoreboard, objective); } catch (Throwable t) { return scoreboard.listPlayerScores(objective); } }
@Redirect(method = "displayScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/scores/Objective;getDisplayName()Lnet/minecraft/network/chat/Component;"))
private Component ec$hideSidebarTitle(Objective objective) { try { return ScoreboardLines.INSTANCE.hidesTitle() ? Component.empty() : objective.getDisplayName(); } catch (Throwable t) { return objective.getDisplayName(); } }
@Inject(method = "extractScoreboardSidebar", at = @At("HEAD")) private void ec$sidebarFrame(GuiGraphicsExtractor graphics, DeltaTracker delta, CallbackInfo ci) { int cap = RetainedHudCache.capturingLayer();
if (cap == RetainedHudCache.LAYER_NONE || cap == RetainedHudCache.LAYER_STATIC_PACKETS) ScoreboardNametags.frameStart();
}
@Inject(method = "displayScoreboardSidebar", at = @At("HEAD"), cancellable = true) private void ec$moveSidebar(GuiGraphicsExtractor graphics, Objective objective, CallbackInfo ci) { if (ScoreboardLines.hideAll) { ci.cancel(); return; }
if (!ScoreboardNametags.moving || ScoreboardNametags.drawing) {
if (!Aeterna.enabled) return;
Font font = this.getFont();
Scoreboard scoreboard = objective.getScoreboard();
int version = ScoreboardLines.version, settings = ScoreboardLines.settingsMask(), epoch = RenderStateCache.currentEpoch();
Component rawTitle = objective.getDisplayName();
NumberFormat rawFormat = objective.numberFormat();
PreparedSidebar sidebar = this.aeterna$cachedSidebar;
if (sidebar == null || objective != aeterna$cachedObjective || scoreboard != aeterna$cachedScoreboard || font != aeterna$cachedFont || version != aeterna$cachedVersion || settings != aeterna$cachedSettings || epoch != aeterna$cachedEpoch || !Objects.equals(rawTitle, aeterna$cachedRawTitle) || !Objects.equals(rawFormat, aeterna$cachedNumberFormat)) {
sidebar = aeterna$buildSidebar(scoreboard, objective, font, rawTitle);
aeterna$cachedSidebar = sidebar; aeterna$cachedObjective = objective; aeterna$cachedScoreboard = scoreboard; aeterna$cachedFont = font;
aeterna$cachedVersion = version; aeterna$cachedSettings = settings; aeterna$cachedEpoch = epoch;
aeterna$cachedRawTitle = rawTitle; aeterna$cachedNumberFormat = rawFormat;
}
int lineHeight = 9, rowCount = sidebar.rows.length, totalHeight = rowCount * lineHeight;
int bottom = graphics.guiHeight() / 2 + totalHeight / 3, x1 = graphics.guiWidth() - sidebar.maxWidth - 3, x2 = graphics.guiWidth() - 1, top = bottom - totalHeight;
int bodyColor = ScoreboardNametags.sidebarFill(Visibility.sidebarBack(minecraft.options.getBackgroundColor(0.3F), false));
int titleColor = ScoreboardNametags.sidebarFill(Visibility.sidebarBack(minecraft.options.getBackgroundColor(0.4F), true));
boolean shadow = Visibility.sidebarShadow(false);
int titleTop = top - lineHeight - 1, titleBottom = top - 1;
if (ScoreboardNametags.drawing) ScoreboardNametags.fillSeen(Math.min(x1 - 2, x2), Math.min(titleTop, titleBottom), Math.max(x1 - 2, x2), Math.max(titleTop, titleBottom));
graphics.fill(x1 - 2, titleTop, x2, titleBottom, titleColor);
if (ScoreboardNametags.drawing) ScoreboardNametags.fillSeen(Math.min(x1 - 2, x2), Math.min(titleBottom, bottom), Math.max(x1 - 2, x2), Math.max(titleBottom, bottom));
graphics.fill(x1 - 2, titleBottom, x2, bottom, bodyColor);
if (sidebar.titleWidth > 0) graphics.text(font, sidebar.titleVisual, x1 + sidebar.maxWidth / 2 - sidebar.titleWidth / 2, top - lineHeight, -1, shadow);
for (int i = 0; i < rowCount; i++) {
PreparedRow row = sidebar.rows[i];
int y = bottom - (rowCount - i) * lineHeight;
if (row.nameWidth > 0) graphics.text(font, row.nameVisual, x1, y, -1, shadow);
if (row.scoreWidth > 0) graphics.text(font, row.scoreVisual, x2 - row.scoreWidth, y, -1, shadow);
}
ci.cancel();
return;
}
ScoreboardNametags.objective = objective;
ci.cancel();
}
@Unique private static PreparedSidebar aeterna$buildSidebar(Scoreboard scoreboard, Objective objective, Font font, Component rawTitle) { Collection<PlayerScoreEntry> entries;
try { entries = ScoreboardLines.INSTANCE.visibleEntries(scoreboard, objective); } catch (Throwable t) { entries = scoreboard.listPlayerScores(objective); }
List<PlayerScoreEntry> sorted = new ArrayList<>(entries.size());
for (PlayerScoreEntry entry : entries) if (!entry.isHidden()) sorted.add(entry);
sorted.sort(SCORE_DISPLAY_ORDER);
int count = Math.min(sorted.size(), 15);
NumberFormat fmt = objective.numberFormatOrDefault(StyledFormat.SIDEBAR_DEFAULT);
Component titleComp;
try { titleComp = ScoreboardLines.INSTANCE.hidesTitle() ? Component.empty() : rawTitle; } catch (Throwable t) { titleComp = rawTitle; }
FormattedCharSequence titleVisual = titleComp.getVisualOrderText();
int titleWidth = font.width(titleVisual), colonWidth = font.width(": "), maxWidth = titleWidth;
PreparedRow[] rows = new PreparedRow[count];
for (int i = 0; i < count; i++) {
PlayerScoreEntry entry = sorted.get(i);
PlayerTeam team = scoreboard.getPlayersTeam(entry.owner());
FormattedCharSequence nameVisual = PlayerTeam.formatNameForTeam(team, entry.ownerName()).getVisualOrderText();
int nameWidth = font.width(nameVisual);
FormattedCharSequence scoreVisual = entry.formatValue(fmt).getVisualOrderText();
int scoreWidth = font.width(scoreVisual);
maxWidth = Math.max(maxWidth, nameWidth + (scoreWidth > 0 ? colonWidth + scoreWidth : 0));
rows[i] = new PreparedRow(nameVisual, nameWidth, scoreVisual, scoreWidth);
}
return new PreparedSidebar(titleVisual, titleWidth, maxWidth, rows);
}
@WrapOperation(method = "displayScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V"))
private void ec$sidebarFill(GuiGraphicsExtractor graphics, int x1, int y1, int x2, int y2, int color, Operation<Void> original) {
if (ScoreboardNametags.drawing) ScoreboardNametags.fillSeen(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2), Math.max(y1, y2));
original.call(graphics, x1, y1, x2, y2, ScoreboardNametags.sidebarFill(color));
}
}
