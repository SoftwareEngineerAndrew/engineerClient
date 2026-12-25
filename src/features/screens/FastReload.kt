package adm.features.screens

import adm.mixin.PathPackResourcesAccessor
import adm.mixin.ReloadableResourceManagerAccessor
import adm.mixin.SpriteContentsAccessor
import adm.mixin.TextureAtlasAccessor
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.PeriodicNotificationManager
import net.minecraft.client.ResourceLoadStateTracker
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.font.FontManager
import net.minecraft.client.renderer.GpuWarnlistManager
import net.minecraft.client.renderer.ShaderManager
import net.minecraft.client.renderer.texture.MipmapGenerator
import net.minecraft.client.renderer.texture.SpriteLoader
import net.minecraft.client.renderer.texture.TextureAtlas
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.client.renderer.texture.TextureManager
import net.minecraft.client.resources.DryFoliageColorReloadListener
import net.minecraft.client.resources.FoliageColorReloadListener
import net.minecraft.client.resources.GrassColorReloadListener
import net.minecraft.client.resources.SplashManager
import net.minecraft.client.resources.language.LanguageManager
import net.minecraft.client.resources.metadata.gui.GuiMetadataSection
import net.minecraft.client.resources.model.sprite.AtlasManager
import net.minecraft.client.resources.server.DownloadedPackSource
import net.minecraft.client.sounds.SoundManager
import net.minecraft.data.AtlasIds
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.PathPackResources
import net.minecraft.server.packs.repository.PackRepository
import net.minecraft.server.packs.resources.MultiPackResourceManager
import net.minecraft.server.packs.resources.PreparableReloadListener
import net.minecraft.server.packs.resources.ReloadInstance
import net.minecraft.server.packs.resources.ReloadableResourceManager
import net.minecraft.server.packs.resources.ResourceFilterSection
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.SimpleReloadInstance
import net.minecraft.util.ARGB
import net.minecraft.util.Mth
import net.minecraft.util.Unit as McUnit
import net.minecraft.util.Util
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.function.Consumer

object FastReload {
    private val log = LoggerFactory.getLogger("ADM-FastReload")

    private const val D_SOUNDS = "sounds"
    private const val D_SHADERS = "shaders"
    private const val D_LANG = "lang"
    private const val D_FONT = "font"
    private const val D_COLORMAPS = "colormaps"
    private const val D_SPLASHES = "splashes"
    private const val D_WARNLIST = "warnlist"
    private const val D_REGIONAL = "regional"
    private const val D_MODELS = "models"
    private val NON_TEXTURE_DOMAINS = listOf(
        D_SOUNDS, D_SHADERS, D_LANG, D_FONT, D_COLORMAPS, D_SPLASHES, D_WARNLIST, D_REGIONAL, D_MODELS
    )

    private data class FileStamp(val isZip: Boolean, val stamp: Long)

    private class PackSnapshot(
        val staticPackIds: List<String>,
        val overlayFiles: Map<String, FileStamp>,
        val domainHashes: Map<String, Long>,
        val canDiff: Boolean,
        val canInPlace: Boolean,
    )

    private class BgJob(
        val reload: ReloadInstance,
        val startNs: Long,
        val newSnap: PackSnapshot,
        val skippedCount: Int,
        val tracker: ResourceLoadStateTracker,
        val downloaded: DownloadedPackSource,
        val future: CompletableFuture<Void>,
        val onRollback: Consumer<Throwable>,
    )

    private class PendingStage2(
        val manager: ResourceManager,
        val listeners: List<PreparableReloadListener>,
        val fontManager: FontManager?,
        val bg: Executor,
        val game: Executor,
        val profiled: Boolean,
        val snap: PackSnapshot,
        val bootStartNs: Long,
    )

    private class ActiveStage2(
        val reload: ReloadInstance,
        val fontManager: FontManager?,
        val snap: PackSnapshot,
        val startNs: Long,
        val bootStartNs: Long,
    )

    private class PatchTarget(
        val atlas: TextureAtlas,
        val sprite: TextureAtlasSprite,
        val textureId: Identifier,
    )

    private class PreparedPatch(
        val target: PatchTarget,
        val mips: Array<NativeImage>,
    )

    @Volatile private var initialBootSplit = false
    @Volatile private var pendingStage2: PendingStage2? = null
    @Volatile private var activeStage2: ActiveStage2? = null
    @Volatile private var prevSnapshot: PackSnapshot? = null
    @Volatile private var activeBg: BgJob? = null
    @Volatile private var activeInPlace = false
    @Volatile private var inPlaceProgress = 0f
    @Volatile private var queuedFuture: CompletableFuture<Void>? = null

    @JvmStatic
    fun isReloading(): Boolean = activeBg != null || activeInPlace || activeStage2 != null

    // Progress bar animation state (render thread only).
    private var barProgress = 0f
    private var barVisible = false
    private var barDoneAtMs = -1L

    // Transient per-createReload state (main thread only).
    private var pendingSkipDomains: Set<String>? = null
    private var lastSkippedCount = 0
    private var lastCreatePacks: List<PackResources>? = null

    @JvmStatic
    fun onCreateReload(type: PackType, packs: List<PackResources>) {
        if (type != PackType.CLIENT_RESOURCES) return
        HypixelPack.updateActiveState(packs)
        lastCreatePacks = packs
        if (activeBg == null && pendingSkipDomains == null && initialBootSplit) {
            prevSnapshot = snapshot(packs)
        }
    }

    @JvmStatic
    fun createReloadInstance(
        type: PackType,
        manager: ResourceManager,
        listeners: List<PreparableReloadListener>,
        bg: Executor,
        game: Executor,
        initial: CompletableFuture<McUnit>,
        profiled: Boolean,
    ): ReloadInstance {
        if (type != PackType.CLIENT_RESOURCES) {
            return SimpleReloadInstance.create(manager, listeners, bg, game, initial, profiled)
        }

        val packs = lastCreatePacks
        lastCreatePacks = null

        // Early Interactive Title Screen: split the very first client boot into Stage 1 (UI only) + Stage 2 (world/models/sounds).
        if (!initialBootSplit && Screens.hidesLoadingScreen()) {
            initialBootSplit = true
            val atlasManager = listeners.filterIsInstance<AtlasManager>().firstOrNull()
            val fontManager = listeners.filterIsInstance<FontManager>().firstOrNull()
            if (atlasManager != null && packs != null) {
                val bootStartNs = System.nanoTime()
                val stage1 = ArrayList<PreparableReloadListener>(8)
                val stage2 = ArrayList<PreparableReloadListener>(listeners.size)
                var guiAdded = false
                for (l in listeners) {
                    if (isStage1Listener(l)) {
                        // Ensure GUI atlas uploads before FontManager.apply runs.
                        if (l is FontManager && !guiAdded) {
                            stage1.add(GuiAtlasBootstrapListener(atlasManager))
                            guiAdded = true
                        }
                        stage1.add(l)
                    } else {
                        stage2.add(l)
                    }
                }
                if (!guiAdded) stage1.add(GuiAtlasBootstrapListener(atlasManager))
                val snap = snapshot(packs)
                pendingStage2 = PendingStage2(manager, stage2, fontManager, bg, game, profiled, snap, bootStartNs)
                log.info("Early boot split: {} Stage-1 UI listeners, {} Stage-2 background listeners", stage1.size, stage2.size)
                return SimpleReloadInstance.create(manager, stage1, bg, game, initial, profiled)
            }
        }

        // A subsequent full reload supersedes any pending Stage-2 boot split.
        if (pendingSkipDomains == null) {
            pendingStage2 = null
        }

        if (packs != null && prevSnapshot == null) {
            prevSnapshot = snapshot(packs)
        }
        val effective = filterListeners(type, listeners)
        return SimpleReloadInstance.create(manager, effective, bg, game, initial, profiled)
    }

    private fun isStage1Listener(l: PreparableReloadListener): Boolean =
        l is LanguageManager ||
            l is TextureManager ||
            l is ShaderManager ||
            l is FontManager ||
            l is SplashManager

    private class GuiAtlasBootstrapListener(private val atlasManager: AtlasManager) : PreparableReloadListener {
        override fun reload(
            state: PreparableReloadListener.SharedState,
            bgExec: Executor,
            barrier: PreparableReloadListener.PreparationBarrier,
            gameExec: Executor,
        ): CompletableFuture<Void> {
            val guiAtlas = atlasManager.getAtlasOrThrow(AtlasIds.GUI)
            return SpriteLoader.create(guiAtlas)
                .loadAndStitch(state.resourceManager(), AtlasIds.GUI, 0, bgExec, setOf(GuiMetadataSection.TYPE))
                .thenCompose { prep -> prep.readyForUpload().thenApply { prep } }
                .thenCompose { prep -> barrier.wait(prep) }
                .thenAcceptAsync({ prep -> guiAtlas.upload(prep) }, gameExec)
        }
    }

    @JvmStatic
    fun launchStage2IfPending() {
        val p = pendingStage2 ?: return
        pendingStage2 = null
        val startNs = System.nanoTime()
        val s1Ms = (startNs - p.bootStartNs) / 1_000_000L
        log.info("Stage 1 UI boot ready in {}ms — showing TitleScreen while Stage 2 loads", s1Ms)
        val reload = SimpleReloadInstance.create(
            p.manager,
            p.listeners,
            p.bg,
            p.game,
            CompletableFuture.completedFuture(McUnit.INSTANCE),
            p.profiled,
        )
        activeStage2 = ActiveStage2(reload, p.fontManager, p.snap, startNs, p.bootStartNs)
        resetBar()
    }

    @JvmStatic
    fun cancelPendingStage2() {
        pendingStage2 = null
    }

    @JvmStatic
    fun awaitStage2(mc: Minecraft) {
        launchStage2IfPending()
        val s2 = activeStage2 ?: return
        if (!s2.reload.isDone) {
            log.info("Waiting for Stage 2 background load before entering world...")
            mc.managedBlock { s2.reload.isDone }
        }
        finishStage2(mc, s2)
    }

    private fun finishStage2(mc: Minecraft, s2: ActiveStage2) {
        if (activeStage2 !== s2) return
        activeStage2 = null
        try {
            s2.reload.checkExceptions()
            (s2.fontManager as? FontManagerRefresher)?.`adm$refreshAtlasProviders`()
            prevSnapshot = s2.snap
            if (mc.level != null) mc.levelExtractor.allChanged()
            val s2Ms = (System.nanoTime() - s2.startNs) / 1_000_000L
            val totalMs = (System.nanoTime() - s2.bootStartNs) / 1_000_000L
            log.info("Stage 2 boot finished in {}ms (total boot {}ms)", s2Ms, totalMs)
        } catch (err: Throwable) {
            log.error("Stage 2 boot reload failed", err)
        }
        markBarDone()
        drainQueued(mc)
    }

    private fun filterListeners(type: PackType, listeners: List<PreparableReloadListener>): List<PreparableReloadListener> {
        if (type != PackType.CLIENT_RESOURCES) return listeners
        val skip = pendingSkipDomains ?: return listeners
        pendingSkipDomains = null
        if (skip.isEmpty()) {
            lastSkippedCount = 0
            return listeners
        }
        val out = ArrayList<PreparableReloadListener>(listeners.size)
        var skipped = 0
        for (l in listeners) {
            val domain = listenerDomain(l)
            if (domain != null && domain in skip) {
                skipped++
            } else {
                out.add(l)
            }
        }
        lastSkippedCount = skipped
        return out
    }

    private fun listenerDomain(l: PreparableReloadListener): String? = when (l) {
        is SoundManager -> D_SOUNDS
        is ShaderManager -> D_SHADERS
        is LanguageManager -> D_LANG
        is FontManager -> D_FONT
        is GrassColorReloadListener, is FoliageColorReloadListener, is DryFoliageColorReloadListener -> D_COLORMAPS
        is SplashManager -> D_SPLASHES
        is GpuWarnlistManager -> D_WARNLIST
        is PeriodicNotificationManager -> D_REGIONAL
        else -> null
    }

    @JvmStatic
    fun startInGameReload(
        mc: Minecraft,
        repo: PackRepository,
        manager: ReloadableResourceManager,
        atlasManager: AtlasManager,
        textureManager: TextureManager,
        tracker: ResourceLoadStateTracker,
        downloaded: DownloadedPackSource,
        onRollback: Consumer<Throwable>,
    ): CompletableFuture<Void> {
        if (activeBg != null || activeInPlace || activeStage2 != null || pendingStage2 != null) {
            val q = queuedFuture ?: CompletableFuture<Void>().also { queuedFuture = it }
            return q
        }

        val startNs = System.nanoTime()
        val future = CompletableFuture<Void>()
        repo.reload()
        val packs = repo.openAllSelected()
        tracker.startReload(ResourceLoadStateTracker.ReloadReason.MANUAL, packs)

        val prev = prevSnapshot
        val next = snapshot(packs)

        // Path 1: In-place GPU sub-texture patching for cold same-resolution texture-only swaps.
        if (prev != null && prev.canInPlace && next.canInPlace
            && prev.staticPackIds == next.staticPackIds
            && prev.overlayFiles != next.overlayFiles
        ) {
            val nonTexSame = NON_TEXTURE_DOMAINS.all { prev.domainHashes[it] == next.domainHashes[it] }
            if (nonTexSame && tryStartInPlace(mc, repo, packs, manager, atlasManager, textureManager, tracker, downloaded, onRollback, prev, next, startNs, future)) {
                return future
            }
        }

        // Path 2: Seamless background reload (no LoadingOverlay) + diff-based listener skipping.
        startBackgroundReload(mc, packs, manager, tracker, downloaded, onRollback, prev, next, startNs, future)
        return future
    }

    private fun tryStartInPlace(
        mc: Minecraft,
        repo: PackRepository,
        packs: List<PackResources>,
        manager: ReloadableResourceManager,
        atlasManager: AtlasManager,
        textureManager: TextureManager,
        tracker: ResourceLoadStateTracker,
        downloaded: DownloadedPackSource,
        onRollback: Consumer<Throwable>,
        prev: PackSnapshot,
        next: PackSnapshot,
        startNs: Long,
        future: CompletableFuture<Void>,
    ): Boolean {
        val changed = HashSet<String>()
        for ((k, v) in next.overlayFiles) if (prev.overlayFiles[k] != v) changed.add(k)
        for (k in prev.overlayFiles.keys) if (k !in next.overlayFiles) changed.add(k)
        if (changed.isEmpty()) return false

        for (p in changed) {
            if (!p.startsWith("assets/") || !p.endsWith(".png")) return false
        }

        val atlases = ArrayList<TextureAtlas>()
        atlasManager.forEach { _, atlas -> atlases.add(atlas) }

        val newMgr = MultiPackResourceManager(PackType.CLIENT_RESOURCES, packs)
        val targets = ArrayList<PatchTarget>()
        var needsStandaloneReload = false

        for (rawPath in changed) {
            val noAssets = rawPath.substring("assets/".length)
            val slash = noAssets.indexOf('/')
            if (slash <= 0) { newMgr.close(); return false }
            val ns = noAssets.substring(0, slash)
            val rel = noAssets.substring(slash + 1)
            if (!rel.startsWith("textures/")) { newMgr.close(); return false }
            val texId = Identifier.tryBuild(ns, rel) ?: run { newMgr.close(); return false }
            val spriteRel = rel.removePrefix("textures/").removeSuffix(".png")
            val spriteId = Identifier.tryBuild(ns, spriteRel)

            var matchedAny = false
            if (spriteId != null) {
                for (atlas in atlases) {
                    val sprite = (atlas as TextureAtlasAccessor).`adm$texturesByName`()[spriteId] ?: continue
                    if (sprite.isAnimated) { newMgr.close(); return false }
                    val metaId = Identifier.tryBuild(ns, "$rel.mcmeta")
                    if (metaId != null && newMgr.getResource(metaId).isPresent) {
                        newMgr.close()
                        return false
                    }
                    targets.add(PatchTarget(atlas, sprite, texId))
                    matchedAny = true
                }
            }
            if (!matchedAny) {
                needsStandaloneReload = true
            }
        }

        activeInPlace = true
        inPlaceProgress = 0.25f
        resetBar()
        val bg = Util.backgroundExecutor().forName("admInPlaceSwap")
        CompletableFuture.supplyAsync({
            val decoded = ArrayList<PreparedPatch>(targets.size)
            try {
                val results = targets.parallelStream().map { target ->
                    val res = newMgr.getResource(target.textureId).orElse(null) ?: return@map null
                    val img = res.open().use { NativeImage.read(it) }
                    val c = target.sprite.contents()
                    if (img.format() != NativeImage.Format.RGBA || img.width != c.width() || img.height != c.height()) {
                        img.close()
                        return@map null
                    }
                    val maxMip = (target.atlas as TextureAtlasAccessor).`adm$maxMipLevel`()
                    val acc = c as SpriteContentsAccessor
                    val mips = if (maxMip > 0) {
                        MipmapGenerator.generateMipLevels(
                            c.name(),
                            arrayOf(img),
                            maxMip,
                            acc.`adm$mipmapStrategy`(),
                            acc.`adm$alphaCutoffBias`(),
                            img.computeTransparency(),
                        )
                    } else {
                        arrayOf(img)
                    }
                    PreparedPatch(target, mips)
                }.toList()

                var ok = true
                for (r in results) {
                    if (r == null) ok = false else decoded.add(r)
                }
                if (!ok) {
                    for (p in decoded) for (m in p.mips) m.close()
                    null
                } else {
                    inPlaceProgress = 0.9f
                    decoded
                }
            } catch (_: Throwable) {
                for (p in decoded) for (m in p.mips) m.close()
                null
            }
        }, bg).whenComplete { prepared, err ->
            mc.execute {
                activeInPlace = false
                if (err != null || prepared == null) {
                    newMgr.close()
                    val freshPacks = repo.openAllSelected()
                    startBackgroundReload(mc, freshPacks, manager, tracker, downloaded, onRollback, prev, next, startNs, future)
                    return@execute
                }
                try {
                    val acc = manager as ReloadableResourceManagerAccessor
                    val oldRes = acc.`adm$resources`()
                    acc.`adm$setResources`(newMgr)
                    oldRes?.close()

                    val encoder = RenderSystem.getDevice().createCommandEncoder()
                    for (p in prepared) {
                        val tex = p.target.atlas.texture
                        val maxMip = (p.target.atlas as TextureAtlasAccessor).`adm$maxMipLevel`()
                        FastAtlas.uploadSpritePatch(encoder, tex, p.target.sprite, p.mips, maxMip)
                        for (m in p.mips) m.close()
                    }

                    val finish: () -> Unit = {
                        HypixelPack.updateActiveState(packs)
                        prevSnapshot = next
                        tracker.finishReload()
                        downloaded.onReloadSuccess()
                        markBarDone()
                        val ms = (System.nanoTime() - startNs) / 1_000_000L
                        log.info(
                            "In-place pack swap finished in {}ms (patched {} atlas sprites, standalone={})",
                            ms, prepared.size, needsStandaloneReload
                        )
                        future.complete(null)
                        drainQueued(mc)
                    }

                    if (needsStandaloneReload) {
                        val barrier = object : PreparableReloadListener.PreparationBarrier {
                            override fun <T : Any> wait(value: T): CompletableFuture<T> = CompletableFuture.completedFuture(value)
                        }
                        textureManager.reload(
                            PreparableReloadListener.SharedState(newMgr),
                            Util.backgroundExecutor().forName("admStandaloneTex"),
                            barrier,
                            mc,
                        ).whenComplete { _, texErr ->
                            mc.execute {
                                if (texErr != null) {
                                    markBarDone()
                                    onRollback.accept(texErr)
                                    future.complete(null)
                                    drainQueued(mc)
                                } else {
                                    finish()
                                }
                            }
                        }
                    } else {
                        finish()
                    }
                } catch (applyErr: Throwable) {
                    for (p in prepared) for (m in p.mips) runCatching { m.close() }
                    markBarDone()
                    onRollback.accept(applyErr)
                    future.complete(null)
                    drainQueued(mc)
                }
            }
        }
        return true
    }

    private fun startBackgroundReload(
        mc: Minecraft,
        packs: List<PackResources>,
        manager: ReloadableResourceManager,
        tracker: ResourceLoadStateTracker,
        downloaded: DownloadedPackSource,
        onRollback: Consumer<Throwable>,
        prev: PackSnapshot?,
        next: PackSnapshot,
        startNs: Long,
        future: CompletableFuture<Void>,
    ) {
        val skip = HashSet<String>()
        if (prev != null && prev.canDiff && next.canDiff
            && prev.staticPackIds == next.staticPackIds
            && prev.overlayFiles != next.overlayFiles
        ) {
            for (d in listOf(D_SOUNDS, D_SHADERS, D_LANG, D_FONT, D_COLORMAPS, D_SPLASHES, D_WARNLIST, D_REGIONAL)) {
                if (prev.domainHashes[d] == next.domainHashes[d]) skip.add(d)
            }
        }
        pendingSkipDomains = skip
        lastSkippedCount = 0
        val reload = manager.createReload(
            Util.backgroundExecutor().forName("resourceLoad"),
            mc,
            CompletableFuture.completedFuture(McUnit.INSTANCE),
            packs,
        )
        pendingSkipDomains = null
        activeBg = BgJob(reload, startNs, next, lastSkippedCount, tracker, downloaded, future, onRollback)
        resetBar()
    }

    fun tick() {
        val mc = Minecraft.getInstance()
        if (pendingStage2 != null && mc.gui.overlay() == null) {
            launchStage2IfPending()
        }
        val s2 = activeStage2
        if (s2 != null && s2.reload.isDone) {
            finishStage2(mc, s2)
        }

        val job = activeBg ?: return
        if (!job.reload.isDone) return
        activeBg = null
        try {
            job.reload.checkExceptions()
            prevSnapshot = job.newSnap
            mc.levelExtractor.allChanged()
            job.tracker.finishReload()
            job.downloaded.onReloadSuccess()
            markBarDone()
            val ms = (System.nanoTime() - job.startNs) / 1_000_000L
            log.info("Background pack reload finished in {}ms (skipped {} listeners)", ms, job.skippedCount)
            job.future.complete(null)
        } catch (err: Throwable) {
            markBarDone()
            job.onRollback.accept(err)
            job.future.complete(null)
        }
        drainQueued(mc)
    }

    private fun resetBar() {
        barProgress = 0f
        barVisible = true
        barDoneAtMs = -1L
    }

    private fun markBarDone() {
        barProgress = 1f
        barVisible = true
        barDoneAtMs = Util.getMillis()
    }

    @JvmStatic
    fun renderProgressBar(g: GuiGraphicsExtractor, inGameHud: Boolean) {
        if (!barVisible) return
        val mc = Minecraft.getInstance()
        if (mc.gui.overlay() != null) return

        val s2 = activeStage2
        val bg = activeBg
        val raw = when {
            s2 != null -> s2.reload.actualProgress
            bg != null -> bg.reload.actualProgress
            activeInPlace -> inPlaceProgress
            else -> 1f
        }

        val active = s2 != null || bg != null || activeInPlace
        val opacity: Float
        if (active) {
            barDoneAtMs = -1L
            barProgress = Mth.clamp(barProgress * 0.85f + raw * 0.15f, 0f, 1f)
            opacity = 1f
        } else {
            barProgress = 1f
            val elapsed = Util.getMillis() - barDoneAtMs
            if (elapsed >= 350L) {
                barVisible = false
                return
            }
            // Hold crisp at 100% for 150ms so completion is unmistakably visible, then fade out over 200ms.
            opacity = if (elapsed <= 150L) 1f else Mth.clamp(1f - (elapsed - 150L) / 200f, 0f, 1f)
        }

        val gw = g.guiWidth()
        val gh = g.guiHeight()
        val w = 180.coerceAtMost(gw - 40)
        val h = 8
        val x0 = (gw - w) / 2
        val y0 = if (inGameHud) 8 else gh - 22
        val x1 = x0 + w
        val y1 = y0 + h

        val borderAlpha = (opacity * 255f).toInt().coerceIn(0, 255)
        val bgAlpha = (opacity * 170f).toInt().coerceIn(0, 255)
        val border = ARGB.color(borderAlpha, 255, 255, 255)
        val back = ARGB.color(bgAlpha, 12, 12, 16)

        // Subtle dark backing + crisp 1px vanilla-style white frame + inner white progress fill.
        g.nextStratum()
        g.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, back)
        g.fill(x0 + 1, y0, x1 - 1, y0 + 1, border)
        g.fill(x0 + 1, y1 - 1, x1 - 1, y1, border)
        g.fill(x0, y0, x0 + 1, y1, border)
        g.fill(x1 - 1, y0, x1, y1, border)

        val fillW = Mth.ceil(((w - 4) * barProgress).toDouble()).coerceIn(0, w - 4)
        if (fillW > 0) {
            g.fill(x0 + 2, y0 + 2, x0 + 2 + fillW, y1 - 2, border)
        }
    }

    private fun drainQueued(mc: Minecraft) {
        val q = queuedFuture ?: return
        queuedFuture = null
        mc.reloadResourcePacks().whenComplete { _, _ -> q.complete(null) }
    }

    private fun snapshot(packs: List<PackResources>): PackSnapshot {
        val staticIds = ArrayList<String>(packs.size)
        val overlays = HashMap<String, FileStamp>()
        var canDiff = true
        var canInPlace = true

        for (pack in packs) {
            val id = pack.packId()
            if (id == "vanilla") {
                staticIds.add(id)
                continue
            }
            val hasFilter = runCatching { pack.getMetadataSection(ResourceFilterSection.TYPE) != null }.getOrDefault(false)
            if (hasFilter) {
                canDiff = false
                canInPlace = false
                staticIds.add(id)
                continue
            }
            when (pack) {
                is FastZipPack -> {
                    val z = pack.`adm$fastZip`()
                    if (z == null) {
                        canDiff = false
                        canInPlace = false
                        staticIds.add(id)
                    } else {
                        val prefix = pack.`adm$prefix`()
                        val search = "${prefix}assets/"
                        z.forEachPrefix(search) { e ->
                            val rel = if (prefix.isEmpty()) e.name else e.name.substring(prefix.length)
                            val stamp = (e.crc32.toLong() shl 32) xor (e.uncompSize.toLong() and 0xFFFFFFFFL)
                            overlays[rel] = FileStamp(true, stamp)
                        }
                    }
                }
                is PathPackResources -> {
                    val root = (pack as PathPackResourcesAccessor).`adm$root`()
                    val assetsDir = root.resolve("assets")
                    if (Files.isDirectory(assetsDir)) {
                        runCatching {
                            Files.walk(assetsDir).use { stream ->
                                stream.forEach { p ->
                                    if (!Files.isRegularFile(p)) return@forEach
                                    val rel = root.relativize(p).toString().replace('\\', '/')
                                    val mtime = Files.getLastModifiedTime(p).toMillis()
                                    val sz = Files.size(p)
                                    val stamp = (mtime shl 20) xor sz
                                    overlays[rel] = FileStamp(false, stamp)
                                }
                            }
                        }.onFailure {
                            canDiff = false
                            canInPlace = false
                        }
                    }
                }
                else -> {
                    // Built-in & mod packs (fabric-*, hypixel-mod-api, programmer_art, etc.):
                    // If the ordered list of static packs is identical across swaps, none of them changed.
                    staticIds.add(id)
                }
            }
        }

        val accum = HashMap<String, Long>(NON_TEXTURE_DOMAINS.size)
        for (d in NON_TEXTURE_DOMAINS) accum[d] = 0L
        for ((path, fs) in overlays) {
            val domain = classifyDomain(path) ?: continue
            var h = mix64(path.hashCode().toLong() shl 32 xor if (fs.isZip) 1L else 2L)
            h = mix64(h xor fs.stamp)
            accum[domain] = (accum[domain] ?: 0L) + h
        }
        return PackSnapshot(staticIds, overlays, accum, canDiff, canInPlace)
    }

    private fun classifyDomain(path: String): String? {
        if (!path.startsWith("assets/")) return null
        val rest = path.substring("assets/".length)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val rel = rest.substring(slash + 1)
        return when {
            rel == "sounds.json" || rel.startsWith("sounds/") -> D_SOUNDS
            rel.startsWith("shaders/") || rel.startsWith("post_effect/") -> D_SHADERS
            rel.startsWith("lang/") -> D_LANG
            rel.startsWith("font/") || rel.startsWith("textures/font/") -> D_FONT
            rel.startsWith("textures/colormap/") -> D_COLORMAPS
            rel == "texts/splashes.txt" -> D_SPLASHES
            rel == "gpu_warnlist.json" -> D_WARNLIST
            rel == "regional_compliancies.json" -> D_REGIONAL
            rel.startsWith("textures/") -> null
            else -> D_MODELS
        }
    }

    private fun mix64(x: Long): Long {
        var z = x + -7046029254386353131L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }
}
