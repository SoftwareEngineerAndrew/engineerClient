package com.engineerclient.skyblock.pv

import com.adm.AdmMod.mc
import com.github.stivais.commodore.Commodore
import com.github.stivais.commodore.utils.GreedyString
import net.fabricmc.loader.api.FabricLoader

object PvCommand {
    val commands: List<Commodore> = buildList {
        add(Commodore("admpv") { runs { name: GreedyString? -> open(name) } })
        if (!FabricLoader.getInstance().isModLoaded("skyblockpv")) add(Commodore("pv") { runs { name: GreedyString? -> open(name) } })
    }

    private fun open(arg: GreedyString?) {
        val name = arg?.string?.trim()?.takeIf { it.isNotEmpty() } ?: mc.user.name
        mc.schedule { mc.setScreenAndShow(PvScreen(name)) }
    }
}
