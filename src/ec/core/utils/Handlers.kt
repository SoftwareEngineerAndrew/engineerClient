package adm.ec.utils.handlers

import java.util.concurrent.CopyOnWriteArrayList

private class ScheduledTask(var ticksLeft: Int, val action: () -> Unit)

private val tasks = CopyOnWriteArrayList<ScheduledTask>()

fun schedule(ticks: Int, action: () -> Unit) {
    if (ticks <= 0) {
        action()
    } else {
        tasks.add(ScheduledTask(ticks, action))
    }
}

object TickScheduler {
    fun tick() {
        if (tasks.isEmpty()) return
        val it = tasks.iterator()
        while (it.hasNext()) {
            val t = it.next()
            t.ticksLeft--
            if (t.ticksLeft <= 0) {
                tasks.remove(t)
                runCatching { t.action() }
            }
        }
    }

    fun clear() = tasks.clear()
}
