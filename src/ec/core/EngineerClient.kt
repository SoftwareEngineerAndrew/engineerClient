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
    val COMMANDS: List<String> = listOf("adm", "engineerclient", "eclient")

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

    private class ErrorBudget {
        var count = 0
        var suppressed = 0
        var lastLogMs = 0L
    }

    private val errorBudgets = java.util.concurrent.ConcurrentHashMap<String, ErrorBudget>()
    private const val MAX_INITIAL_ERRORS = 3
    private const val SUPPRESS_INTERVAL_MS = 30_000L

    @JvmStatic
    fun safely(label: String, block: () -> Unit) {
        try {
            block()
        } catch (t: VirtualMachineError) {
            throw t
        } catch (t: Throwable) {
            val now = System.currentTimeMillis()
            val budget = errorBudgets.computeIfAbsent(label) { ErrorBudget() }
            val shouldLog: Boolean
            val suppressedCount: Int
            synchronized(budget) {
                budget.count++
                if (budget.count <= MAX_INITIAL_ERRORS || now - budget.lastLogMs >= SUPPRESS_INTERVAL_MS) {
                    shouldLog = true
                    suppressedCount = budget.suppressed
                    budget.suppressed = 0
                    budget.lastLogMs = now
                } else {
                    shouldLog = false
                    suppressedCount = 0
                    budget.suppressed++
                }
            }
            if (shouldLog) {
                if (suppressedCount > 0) {
                    logger.warn("[ec] {} failed ({} suppressed)", label, suppressedCount, t)
                } else {
                    logger.warn("[ec] {} failed", label, t)
                }
            }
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
