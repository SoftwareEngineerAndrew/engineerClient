package adm.kit

import net.minecraft.client.gui.GuiGraphicsExtractor
import org.slf4j.LoggerFactory

object Bus {
    private class On<F>(val feature: Feature, val type: Class<*>?, val fn: F)

    private val log = LoggerFactory.getLogger("adm")
    private val failed = HashSet<Feature>()
    private val events = ArrayList<On<(Any) -> Unit>>()
    private val ticks = ArrayList<On<() -> Unit>>()
    private val huds = ArrayList<On<(GuiGraphicsExtractor) -> Unit>>()

    private var liveEvents: Map<Class<*>, Array<On<(Any) -> Unit>>> = emptyMap()
    private var liveTicks: Array<On<() -> Unit>> = emptyArray()
    private var liveHuds: Array<On<(GuiGraphicsExtractor) -> Unit>> = emptyArray()

    @Suppress("UNCHECKED_CAST")
    fun <T> on(f: Feature, type: Class<T>, fn: (T) -> Unit) { events += On(f, type, fn as (Any) -> Unit) }
    fun tick(f: Feature, fn: () -> Unit) { ticks += On(f, null, fn) }
    fun hud(f: Feature, fn: (GuiGraphicsExtractor) -> Unit) { huds += On(f, null, fn) }

    fun rebuild() {
        liveEvents = events.filter { it.feature.enabled }.groupBy { it.type!! }.mapValues { it.value.toTypedArray() }
        liveTicks = ticks.filter { it.feature.enabled }.toTypedArray()
        liveHuds = huds.filter { it.feature.enabled }.toTypedArray()
    }

    fun wants(c: Class<*>) = liveEvents.containsKey(c)
    fun post(e: Any) { for (o in liveEvents[e.javaClass] ?: return) run(o.feature) { o.fn(e) } }
    fun tick() { for (o in liveTicks) run(o.feature) { o.fn() } }
    fun hud(g: GuiGraphicsExtractor) { for (o in liveHuds) run(o.feature) { o.fn(g) } }

    private inline fun run(f: Feature, fn: () -> Unit) {
        try {
            fn()
        } catch (t: VirtualMachineError) {
            throw t
        } catch (t: Throwable) {
            if (failed.add(f)) log.error("{} failed", f.id, t)
        }
    }
}
