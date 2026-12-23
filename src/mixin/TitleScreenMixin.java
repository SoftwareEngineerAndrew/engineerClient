package adm.mixin;

import adm.features.screens.Screens;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FriendsButton;
import net.minecraft.client.gui.components.SpriteIconButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

@Mixin(TitleScreen.class)
public abstract class TitleScreenMixin extends Screen {
    @Shadow private FriendsButton friends;
    @Shadow private boolean fading;
    @Shadow private Component getMultiplayerDisabledReason() { throw new AssertionError(); }

    protected TitleScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "realmsNotificationsEnabled", at = @At("HEAD"), cancellable = true)
    private void adm$noRealmsNotifications(CallbackInfoReturnable<Boolean> cir) {
        if (Screens.cleansMenus()) cir.setReturnValue(false);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void adm$cleanTitleMenu(CallbackInfo ci) {
        if (Screens.hidesLoadingScreen()) this.fading = false;
        if (!Screens.cleansMenus() || minecraft == null || minecraft.isDemo()) return;

        Button singleplayer = null;
        Button multiplayer = null;
        Button options = null;
        Button quit = null;
        Button testWorld = null;
        List<GuiEventListener> toRemove = new ArrayList<>();

        for (GuiEventListener child : this.children()) {
            if (child instanceof FriendsButton || child instanceof SpriteIconButton) {
                toRemove.add(child);
                continue;
            }
            if (!(child instanceof AbstractWidget widget)) continue;
            String key = widget.getMessage().getContents() instanceof TranslatableContents tc ? tc.getKey() : null;
            if ("menu.online".equals(key)
                || "options.language".equals(key)
                || "options.accessibility".equals(key)
                || "accessibility.onboarding.accessibility.button".equals(key)) {
                toRemove.add(child);
                continue;
            }
            if (child instanceof Button button) {
                if ("menu.singleplayer".equals(key)) singleplayer = button;
                else if ("menu.multiplayer".equals(key)) multiplayer = button;
                else if ("menu.options".equals(key)) options = button;
                else if ("menu.quit".equals(key)) quit = button;
                else if ("TW".equals(button.getMessage().getString()) && button.getWidth() == 20) testWorld = button;
            }
        }

        for (GuiEventListener w : toRemove) this.removeWidget(w);
        this.friends = null;

        int y = this.height / 4 + 48;
        int leftX = this.width / 2 - 100;
        int rightX = this.width / 2 + 2;

        Component disabledReason = this.getMultiplayerDisabledReason();
        Tooltip disabledTooltip = disabledReason != null ? Tooltip.create(disabledReason) : null;
        boolean mpAllowed = disabledReason == null;

        Button skyblock = Button.builder(Component.literal("Join Skyblock"), b -> Screens.joinHypixel(this, true))
            .bounds(leftX, y, 98, 20)
            .tooltip(disabledTooltip)
            .build();
        skyblock.active = mpAllowed;
        Button hypixel = Button.builder(Component.literal("Join Hypixel"), b -> Screens.joinHypixel(this, false))
            .bounds(rightX, y, 98, 20)
            .tooltip(disabledTooltip)
            .build();
        hypixel.active = mpAllowed;
        this.addRenderableWidget(skyblock);
        this.addRenderableWidget(hypixel);

        if (singleplayer != null) singleplayer.setY(y + 24);
        if (testWorld != null) testWorld.setY(y + 24);
        if (multiplayer != null) multiplayer.setY(y + 48);
        if (options != null) options.setY(y + 84);
        if (quit != null) quit.setY(y + 84);
    }
}
