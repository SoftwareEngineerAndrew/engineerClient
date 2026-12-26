package com.engineerclient

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object EngineerClient {
    @JvmField
    val devgineer: Boolean = false

    @JvmField
    val logger: Logger = LoggerFactory.getLogger("engineerclient")

    @JvmField
    val COMMANDS: List<String> = listOf("ec", "engineerclient", "adm")

    @JvmStatic
    fun chat(text: String) {
        adm.ec.utils.modMessage(text)
    }

    @JvmStatic
    fun chat(component: Component) {
        adm.ec.utils.modMessage(component)
    }

    @JvmStatic
    val mc: Minecraft
        get() = Minecraft.getInstance()

    @JvmStatic
    fun safely(label: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            logger.warn("[ec] {} failed", label, t)
        }
    }

    @JvmStatic
    fun msg(text: String) {
        adm.ec.utils.modMessage(text)
    }

    @JvmStatic
    fun msg(component: Component) {
        adm.ec.utils.modMessage(component)
    }
}
