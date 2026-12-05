package com.devgineerclient.mixin;

import java.util.List;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

// Recorder HudCapture: tab rows in drawn order (vanilla comparator, 80-row cap), header, footer, open state
@Mixin(PlayerTabOverlay.class)
public interface RecTabOverlayAccessor {

    @Invoker("getPlayerInfos")
    List<PlayerInfo> dc$recPlayerInfos();

    @Accessor("header")
    Component dc$recHeader();

    @Accessor("footer")
    Component dc$recFooter();

    @Accessor("visible")
    boolean dc$recVisible();
}
