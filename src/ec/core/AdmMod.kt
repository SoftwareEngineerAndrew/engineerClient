package adm.ec

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

object AdmMod {
    const val MOD_ID = "engineerclient"
    const val NAME = "EngineerClient"

    @JvmStatic
    val mc: Minecraft
        get() = Minecraft.getInstance()

    @JvmStatic
    val logger: Logger = LoggerFactory.getLogger("adm-ec")

    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "adm-ec-bg").apply { isDaemon = true }
    }

    val configDir: Path by lazy {
        runCatching { FabricLoader.getInstance().configDir.resolve("adm") }
            .getOrElse { Path.of("config", "adm") }
    }

    val gameDir: Path by lazy {
        runCatching { FabricLoader.getInstance().gameDir }
            .getOrElse { Path.of(".") }
    }
}
