package com.engineerclient.mixin;

import com.engineerclient.misc.ScoreboardLines;
import com.engineerclient.render.ScoreboardNametags;
import com.engineerclient.render.Visibility;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.Aeterna;
import io.github.aeterna.RenderStateCache;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.numbers.NumberFormat;
import net.minecraft.network.chat.numbers.StyledFormat;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * The scoreboard line hider's one hook: the sidebar renderer asking the scoreboard which score
 * entries it has to draw. Handing back a shorter list is the whole mechanism — the renderer then
 * measures and boxes only the lines that are left, so a hidden line leaves no gap and the sidebar
 * shrinks around it.
 *
 * Nothing else sees this. The scoreboard itself is untouched, so ADM's area detection and
 * anything else reading the sidebar still get every line; they just are not drawn.
 */
@Mixin(Hud.class)
public abstract class ScoreboardSidebarMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Final
    private static Comparator<PlayerScoreEntry> SCORE_DISPLAY_ORDER;

    @Shadow
    public abstract Font getFont();

    @Unique
    private Objective aeterna$cachedObjective;

    @Unique
    private Scoreboard aeterna$cachedScoreboard;

    @Unique
    private Font aeterna$cachedFont;

    @Unique
    private int aeterna$cachedVersion = -1;

    @Unique
    private int aeterna$cachedSettings = -1;

    @Unique
    private int aeterna$cachedEpoch = -1;

    @Unique
    private Component aeterna$cachedRawTitle;

    @Unique
    private NumberFormat aeterna$cachedNumberFormat;

    @Unique
    private PreparedSidebar aeterna$cachedSidebar;

    @Unique
    private record PreparedRow(
        FormattedCharSequence nameVisual,
        int nameWidth,
        FormattedCharSequence scoreVisual,
        int scoreWidth
    ) {
    }

    @Unique
    private record PreparedSidebar(
        FormattedCharSequence titleVisual,
        int titleWidth,
        int maxWidth,
        PreparedRow[] rows
    ) {
    }

    @Redirect(
        method = "displayScoreboardSidebar",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/scores/Scoreboard;listPlayerScores(Lnet/minecraft/world/scores/Objective;)Ljava/util/Collection;"
        )
    )
    private Collection<PlayerScoreEntry> ec$hideSidebarLines(Scoreboard scoreboard, Objective objective) {
        try {
            return ScoreboardLines.INSTANCE.visibleEntries(scoreboard, objective);
        } catch (Throwable t) {
            // a broken pattern must never cost you the sidebar mid-run
            return scoreboard.listPlayerScores(objective);
        }
    }

    /**
     * The sidebar's title ("SKYBLOCK") is drawn from the objective rather than from a score entry,
     * so filtering the lines cannot reach it. Handing back an empty component removes the text
     * without touching the objective itself.
     */
    @Redirect(
        method = "displayScoreboardSidebar",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/scores/Objective;getDisplayName()Lnet/minecraft/network/chat/Component;"
        )
    )
    private Component ec$hideSidebarTitle(Objective objective) {
        try {
            return ScoreboardLines.INSTANCE.hidesTitle() ? Component.empty() : objective.getDisplayName();
        } catch (Throwable t) {
            return objective.getDisplayName();
        }
    }

    @Inject(method = "extractScoreboardSidebar", at = @At("HEAD"))
    private void ec$sidebarFrame(GuiGraphicsExtractor graphics, DeltaTracker delta, CallbackInfo ci) {
        int cap = io.github.aeterna.gui.RetainedHudCache.capturingLayer();
        if (cap == io.github.aeterna.gui.RetainedHudCache.LAYER_NONE || cap == io.github.aeterna.gui.RetainedHudCache.LAYER_STATIC_PACKETS) {
            ScoreboardNametags.frameStart();
        }
    }

    @Inject(method = "displayScoreboardSidebar", at = @At("HEAD"), cancellable = true)
    private void ec$moveSidebar(GuiGraphicsExtractor graphics, Objective objective, CallbackInfo ci) {
        if (ScoreboardLines.hideAll) { ci.cancel(); return; }
        if (!ScoreboardNametags.moving || ScoreboardNametags.drawing) {
            if (!Aeterna.enabled) {
                return;
            }
            Font font = this.getFont();
            Scoreboard scoreboard = objective.getScoreboard();
            int version = ScoreboardLines.version;
            int settings = ScoreboardLines.settingsMask();
            int epoch = RenderStateCache.currentEpoch();
            Component rawTitle = objective.getDisplayName();
            NumberFormat rawFormat = objective.numberFormat();

            PreparedSidebar sidebar = this.aeterna$cachedSidebar;
            if (sidebar == null
                || objective != this.aeterna$cachedObjective
                || scoreboard != this.aeterna$cachedScoreboard
                || font != this.aeterna$cachedFont
                || version != this.aeterna$cachedVersion
                || settings != this.aeterna$cachedSettings
                || epoch != this.aeterna$cachedEpoch
                || !Objects.equals(rawTitle, this.aeterna$cachedRawTitle)
                || !Objects.equals(rawFormat, this.aeterna$cachedNumberFormat)) {
                sidebar = aeterna$buildSidebar(scoreboard, objective, font, rawTitle);
                this.aeterna$cachedSidebar = sidebar;
                this.aeterna$cachedObjective = objective;
                this.aeterna$cachedScoreboard = scoreboard;
                this.aeterna$cachedFont = font;
                this.aeterna$cachedVersion = version;
                this.aeterna$cachedSettings = settings;
                this.aeterna$cachedEpoch = epoch;
                this.aeterna$cachedRawTitle = rawTitle;
                this.aeterna$cachedNumberFormat = rawFormat;
            }

            int lineHeight = 9;
            int rowCount = sidebar.rows.length;
            int totalHeight = rowCount * lineHeight;
            int bottom = graphics.guiHeight() / 2 + totalHeight / 3;
            int x1 = graphics.guiWidth() - sidebar.maxWidth - 3;
            int x2 = graphics.guiWidth() - 3 + 2;
            int top = bottom - totalHeight;

            int bodyColor = ScoreboardNametags.sidebarFill(Visibility.sidebarBack(this.minecraft.options.getBackgroundColor(0.3F), false));
            int titleColor = ScoreboardNametags.sidebarFill(Visibility.sidebarBack(this.minecraft.options.getBackgroundColor(0.4F), true));
            boolean shadow = Visibility.sidebarShadow(false);

            int titleTop = top - lineHeight - 1;
            int titleBottom = top - 1;
            if (ScoreboardNametags.drawing) {
                ScoreboardNametags.fillSeen(Math.min(x1 - 2, x2), Math.min(titleTop, titleBottom), Math.max(x1 - 2, x2), Math.max(titleTop, titleBottom));
            }
            graphics.fill(x1 - 2, titleTop, x2, titleBottom, titleColor);

            if (ScoreboardNametags.drawing) {
                ScoreboardNametags.fillSeen(Math.min(x1 - 2, x2), Math.min(titleBottom, bottom), Math.max(x1 - 2, x2), Math.max(titleBottom, bottom));
            }
            graphics.fill(x1 - 2, titleBottom, x2, bottom, bodyColor);

            if (sidebar.titleWidth > 0) {
                graphics.text(font, sidebar.titleVisual, x1 + sidebar.maxWidth / 2 - sidebar.titleWidth / 2, top - lineHeight, -1, shadow);
            }
            for (int i = 0; i < rowCount; i++) {
                PreparedRow row = sidebar.rows[i];
                int y = bottom - (rowCount - i) * lineHeight;
                if (row.nameWidth > 0) {
                    graphics.text(font, row.nameVisual, x1, y, -1, shadow);
                }
                if (row.scoreWidth > 0) {
                    graphics.text(font, row.scoreVisual, x2 - row.scoreWidth, y, -1, shadow);
                }
            }
            ci.cancel();
            return;
        }
        ScoreboardNametags.objective = objective;
        ci.cancel();
    }

    @Unique
    private static PreparedSidebar aeterna$buildSidebar(
        Scoreboard scoreboard, Objective objective, Font font, Component rawTitle
    ) {
        Collection<PlayerScoreEntry> entries;
        try {
            entries = ScoreboardLines.INSTANCE.visibleEntries(scoreboard, objective);
        } catch (Throwable t) {
            entries = scoreboard.listPlayerScores(objective);
        }

        List<PlayerScoreEntry> sorted = new ArrayList<>(entries.size());
        for (PlayerScoreEntry entry : entries) {
            if (!entry.isHidden()) {
                sorted.add(entry);
            }
        }
        sorted.sort(SCORE_DISPLAY_ORDER);
        int count = Math.min(sorted.size(), 15);

        NumberFormat fmt = objective.numberFormatOrDefault(StyledFormat.SIDEBAR_DEFAULT);
        Component titleComp;
        try {
            titleComp = ScoreboardLines.INSTANCE.hidesTitle() ? Component.empty() : rawTitle;
        } catch (Throwable t) {
            titleComp = rawTitle;
        }

        FormattedCharSequence titleVisual = titleComp.getVisualOrderText();
        int titleWidth = font.width(titleVisual);
        int colonWidth = font.width(": ");
        int maxWidth = titleWidth;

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
