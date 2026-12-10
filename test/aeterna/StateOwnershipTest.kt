package io.github.aeterna

import net.minecraft.client.renderer.entity.state.ArmorStandRenderState
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.entity.state.ZombieRenderState
import net.minecraft.world.phys.Vec3
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.File
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

// Ownership table (StateOwnership) against the 26.3 jar, the review of every borrowed type, and the walk it gives StateKey.
class StateOwnershipTest {
    companion object {
        val jar: File = File(EntityRenderState::class.java.protectionDomain.codeSource.location.toURI())
        internal val scan: StateOwnershipScan by lazy { StateOwnershipScan.of(jar) }
        private var booted = false

        fun boot() {
            if (booted) return
            net.minecraft.SharedConstants.tryDetectVersion()
            net.minecraft.server.Bootstrap.bootStrap()
            booted = true
        }

        // why identity (or content) is exact for each borrowed declared type: the drawn content can't change while the reference stays
        const val ENUM = "enum"
        const val RECORD = "record"
        const val FLAT = "flat"
        const val LIVE = "live"
        const val IDENTITY = "identity"
        val REVIEW: Map<String, Pair<String, String>> = mapOf(
            "java/lang/Object" to (IDENTITY to "special-renderer argument: one of SPECIAL_ARGUMENTS"),
            "java/util/function/Supplier" to (IDENTITY to "extents: a baked model's final memoized supplier or NO_EXTENTS_SUPPLIER"),
            "net/minecraft/client/model/HumanoidModel\$ArmPose" to (ENUM to ""),
            "net/minecraft/client/model/animal/parrot/ParrotModel\$Pose" to (ENUM to ""),
            "net/minecraft/client/renderer/block/dispatch/BlockStateModelPart" to (IDENTITY to "parts of baked block models, immutable after bake"),
            "net/minecraft/client/renderer/item/ItemStackRenderState\$FoilType" to (ENUM to ""),
            "net/minecraft/client/renderer/rendertype/RenderType" to (IDENTITY to "all fields final, interned by RenderTypes' memoized factories"),
            "net/minecraft/client/renderer/special/SpecialModelRenderer" to (IDENTITY to "baked once per model; draws from its final fields and the argument"),
            "net/minecraft/client/renderer/texture/TextureAtlasSprite" to (IDENTITY to "stitched sprite: final UVs and contents reference (pixels live on the GPU)"),
            "net/minecraft/client/resources/model/cuboid/ItemTransform" to (RECORD to "baked transform, its Vector3fc parts never mutated"),
            "net/minecraft/client/resources/model/geometry/ItemQuads" to (RECORD to "baked quad lists, immutable"),
            "net/minecraft/client/resources/model/sprite/Material\$Baked" to (RECORD to "final sprite + flag"),
            "net/minecraft/core/BlockPos" to (FLAT to ""),
            "net/minecraft/core/Direction" to (ENUM to ""),
            "net/minecraft/core/Holder" to (IDENTITY to "registry holder, bound once when the registry loads"),
            "net/minecraft/core/Rotations" to (FLAT to ""),
            "net/minecraft/network/chat/Component" to (IDENTITY to "built per extract or held by entity data; vanilla never appends to a component it handed out"),
            "net/minecraft/resources/Identifier" to (IDENTITY to "two final strings"),
            "net/minecraft/world/InteractionHand" to (ENUM to ""),
            "net/minecraft/world/entity/Crackiness\$Level" to (ENUM to ""),
            "net/minecraft/world/entity/Display\$RenderState" to (RECORD to "rebuilt by Display.updateRenderState when its data changes; interpolators final"),
            "net/minecraft/world/entity/Display\$TextDisplay\$CachedInfo" to (RECORD to "rebuilt when text or width changes; immutable line list"),
            "net/minecraft/world/entity/Display\$TextDisplay\$TextRenderState" to (RECORD to "rebuilt when the display data changes"),
            "net/minecraft/world/entity/EntityType" to (IDENTITY to "registry singleton; its only non-final field is the description memo"),
            "net/minecraft/world/entity/HumanoidArm" to (ENUM to ""),
            "net/minecraft/world/entity/LivingEntity\$SwingDescription" to (RECORD to "enum hand, SwingAnimation record, int"),
            "net/minecraft/world/entity/Pose" to (ENUM to ""),
            "net/minecraft/world/entity/animal/axolotl/Axolotl\$Variant" to (ENUM to ""),
            "net/minecraft/world/entity/animal/chicken/ChickenVariant" to (RECORD to "registry value"),
            "net/minecraft/world/entity/animal/cow/CowVariant" to (RECORD to "registry value"),
            "net/minecraft/world/entity/animal/cow/MushroomCow\$Variant" to (ENUM to ""),
            "net/minecraft/world/entity/animal/equine/Llama\$Variant" to (ENUM to ""),
            "net/minecraft/world/entity/animal/equine/Markings" to (ENUM to ""),
            "net/minecraft/world/entity/animal/equine/Variant" to (ENUM to ""),
            "net/minecraft/world/entity/animal/fish/Salmon\$Variant" to (ENUM to ""),
            "net/minecraft/world/entity/animal/fish/TropicalFish\$Pattern" to (ENUM to ""),
            "net/minecraft/world/entity/animal/fox/Fox\$Variant" to (ENUM to ""),
            "net/minecraft/world/entity/animal/golem/CopperGolemState" to (ENUM to ""),
            "net/minecraft/world/entity/animal/nautilus/ZombieNautilusVariant" to (RECORD to "registry value"),
            "net/minecraft/world/entity/animal/panda/Panda\$Gene" to (ENUM to ""),
            "net/minecraft/world/entity/animal/parrot/Parrot\$Variant" to (ENUM to ""),
            "net/minecraft/world/entity/animal/pig/PigVariant" to (RECORD to "registry value"),
            "net/minecraft/world/entity/animal/rabbit/Rabbit\$Variant" to (ENUM to ""),
            "net/minecraft/world/entity/decoration/painting/PaintingVariant" to (RECORD to "registry value"),
            "net/minecraft/world/entity/monster/illager/AbstractIllager\$IllagerArmPose" to (ENUM to ""),
            "net/minecraft/world/entity/monster/piglin/PiglinArmPose" to (ENUM to ""),
            "net/minecraft/world/entity/npc/villager/VillagerData" to (RECORD to "holders + level"),
            "net/minecraft/world/entity/player/PlayerSkin" to (RECORD to "final texture assets + model"),
            "net/minecraft/world/item/DyeColor" to (ENUM to ""),
            "net/minecraft/world/item/ItemDisplayContext" to (ENUM to ""),
            "net/minecraft/world/item/ItemStack" to (IDENTITY to "copies never mutated after extract: item, count and the copy-on-write patch map (StateKey.stackKey)"),
            "net/minecraft/world/item/component/ResolvableProfile" to (IDENTITY to "data component: final fields, resolving makes a new object"),
            "net/minecraft/world/level/CardinalLighting" to (FLAT to ""),
            "net/minecraft/world/level/block/SkullBlock\$Type" to (IDENTITY to "skull type constants (SkullBlock.Types)"),
            "net/minecraft/world/level/block/WeatheringCopper\$WeatherState" to (ENUM to ""),
            "net/minecraft/world/level/block/state/BlockState" to (IDENTITY to "registry block state, immutable"),
            "net/minecraft/world/level/lighting/LevelLightEngine" to (LIVE to "light at a position changes behind the same engine"),
            "net/minecraft/world/level/saveddata/maps/MapId" to (FLAT to ""),
            "net/minecraft/world/phys/Vec3" to (FLAT to ""),
            "net/minecraft/world/phys/shapes/VoxelShape" to (IDENTITY to "immutable apart from its face memo"),
            "org/joml/Matrix4fc" to (IDENTITY to "baked wrappers' final transformation; a Matrix4f is reference-free and hashed by content anyway"),
        )

        // runtime types of LayerRenderState.argumentForSpecialRendering: every SpecialModelRenderer.extractArgument in the jar
        val SPECIAL_ARGUMENTS: Map<String, String> = mapOf(
            "net/minecraft/client/renderer/PlayerSkinRenderCache\$RenderInfo" to "from getOrDefault: final profile + skin, the rest memos of them",
            "net/minecraft/core/component/DataComponentMap" to "item prototype or a fresh copy nobody else holds",
            "net/minecraft/world/level/block/entity/BannerPatternLayers" to "immutable record",
            "net/minecraft/world/level/block/entity/PotDecorations" to "immutable record",
            "java/lang/Void" to "always null",
        )

        // both fresh and borrowed stores: walked; reference-free either way
        val MIXED = setOf(
            "net/minecraft/client/renderer/block/MovingBlockRenderState.blockPos",
            "net/minecraft/client/renderer/entity/state/GuardianRenderState.eyePosition",
            "net/minecraft/client/renderer/item/ItemStackRenderState.cachedModelBoundingBox",
        )

        fun flat(c: Class<*>): Boolean {
            var k: Class<*>? = c
            while (k != null && k != Any::class.java) {
                if (k.declaredFields.any { !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }) return false
                k = k.superclass
            }
            return true
        }

        fun cls(internal: String): Class<*> = Class.forName(internal.replace('/', '.'), false, StateOwnershipTest::class.java.classLoader)
    }

    @Test fun tableMatchesJar() {
        val shipped = StateOwnership::class.java.getResourceAsStream(StateOwnership.RESOURCE)!!.use { String(it.readAllBytes()) }
        val fresh = scan.text()
        if (shipped != fresh) {
            val out = File("build/state-ownership.txt")
            out.writeText(fresh)
            fail("ownership table drifted from the jar: review ${out.absolutePath} and copy it to src/resources${StateOwnership.RESOURCE}")
        }
    }

    @Test fun everyBorrowedTypeReviewed() {
        assertEquals(REVIEW.keys.sorted(), scan.borrowedTypes.keys.sorted(), "new or gone borrowed types: review them (StateOwnershipTest.REVIEW)")
        for ((type, review) in REVIEW) {
            val c = cls(type)
            when (review.first) {
                ENUM -> assertTrue(c.isEnum, type)
                RECORD -> assertTrue(c.isRecord, type)
                FLAT -> assertTrue(flat(c), type)
                LIVE -> assertTrue(type in StateOwnership.LIVE_TYPES, type)
                else -> assertTrue(review.second.isNotEmpty(), type)
            }
        }
        for ((field, mode) in scan.table) {
            val type = scan.borrowedTypes.entries.firstOrNull { field in it.value }?.key ?: continue
            assertEquals(if (type in StateOwnership.LIVE_TYPES) "L" else "B", mode, field)
        }
    }

    @Test fun specialArgumentsReviewed() {
        val found = sortedSetOf<String>()
        JarFile(jar).use { j ->
            for (e in j.entries()) {
                if (!e.name.startsWith("net/minecraft/") || !e.name.endsWith(".class")) continue
                val bytes = j.getInputStream(e).readBytes()
                if (String(bytes, Charsets.ISO_8859_1).indexOf("extractArgument") < 0) continue
                val c = ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_CODE) }
                for (m in c.methods) {
                    if (m.name != "extractArgument" || m.desc.substringBefore(')') != "(Lnet/minecraft/world/item/ItemStack;") continue
                    if (m.access and (Opcodes.ACC_BRIDGE or Opcodes.ACC_ABSTRACT) != 0) continue
                    found += org.objectweb.asm.Type.getReturnType(m.desc).internalName
                }
            }
        }
        assertEquals(SPECIAL_ARGUMENTS.keys.toSortedSet(), found)
    }

    @Test fun mixedFieldsReviewed() {
        assertEquals(MIXED, scan.mixed.toSet())
        for (f in MIXED) assertTrue(scan.table[f]!!.startsWith("O"), f)
    }

    // the owned class graph has no cycle, so a walk's depth is bounded by it (no depth limit needed)
    @Test fun ownedGraphAcyclic() {
        val state = HashMap<String, Int>()
        fun visit(c: String, path: List<String>) {
            when (state[c]) {
                1 -> fail("owned cycle: ${path + c}")
                2 -> return
            }
            state[c] = 1
            for (n in scan.ownedEdges[c].orEmpty()) visit(n, path + c)
            state[c] = 2
        }
        for (c in scan.closure) visit(c, emptyList())
    }

    // BlockModelRenderState.randomSource (X): only read by scratchRandomSource, which reseeds or creates it before returning it
    @Test fun unreadFieldIsReseeded() {
        val readers = mutableSetOf<String>()
        JarFile(jar).use { j ->
            for (e in j.entries()) {
                if (!e.name.startsWith("net/minecraft/") || !e.name.endsWith(".class")) continue
                val bytes = j.getInputStream(e).readBytes()
                if (String(bytes, Charsets.ISO_8859_1).indexOf("randomSource") < 0) continue
                val c = ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_FRAMES) }
                for (m in c.methods) {
                    if (m.instructions.any { it is FieldInsnNode && it.opcode == Opcodes.GETFIELD && it.name == "randomSource" && it.owner == "net/minecraft/client/renderer/block/BlockModelRenderState" }) {
                        readers += c.name + "." + m.name + m.desc
                    }
                }
            }
        }
        assertEquals(setOf("net/minecraft/client/renderer/block/BlockModelRenderState.scratchRandomSource(J)Lnet/minecraft/util/RandomSource;"), readers)
        val c = com.engineerclient.misc.HookWaveTest.node("net/minecraft/client/renderer/block/BlockModelRenderState")
        val m = com.engineerclient.misc.HookWaveTest.method(c, "scratchRandomSource", "(J)Lnet/minecraft/util/RandomSource;")
        val calls = m.instructions.filterIsInstance<MethodInsnNode>().map { it.name }
        assertTrue("setSeed" in calls && "create" in calls, calls.toString())
        assertEquals("X", scan.table["net/minecraft/client/renderer/block/BlockModelRenderState.randomSource"])
    }

    private val keys = HashMap<Any, LongArray>()

    private fun cmp(s: Any, valid: Boolean = true): Int {
        val k = keys.getOrPut(s) { LongArray(StateKey.slots(s.javaClass)) }
        return StateKey.compareAndStore(s, k, valid, 0L)
    }

    // nodes hashed by one compare: walked, borrowed
    private fun nodes(s: Any): Pair<Long, Long> {
        val was = LiveStateStats.timed
        LiveStateStats.timed = true
        try {
            val a = StateKey.walkStats(s.javaClass)
            assertNotEquals(-2, cmp(s, false), "${s.javaClass.simpleName} unkeyable")
            val b = StateKey.walkStats(s.javaClass)
            return (b[1] - a[1]) to (b[2] - a[2])
        } finally {
            LiveStateStats.timed = was
        }
    }

    private fun playerHeadStand(): ArmorStandRenderState {
        val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").also { it.isAccessible = true }.get(null) as sun.misc.Unsafe
        val cache = unsafe.allocateInstance(net.minecraft.client.renderer.PlayerSkinRenderCache::class.java)
        val ctor = net.minecraft.client.renderer.special.PlayerHeadSpecialRenderer::class.java.declaredConstructors.single().also { it.isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val head = ctor.newInstance(cache, null) as net.minecraft.client.renderer.special.SpecialModelRenderer<Any>
        val info = unsafe.allocateInstance(net.minecraft.client.renderer.PlayerSkinRenderCache.RenderInfo::class.java)
        net.minecraft.client.renderer.PlayerSkinRenderCache.RenderInfo::class.java.getDeclaredField("itemRenderType").also { it.isAccessible = true }
            .set(info, net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucent(net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/steve.png")))
        val s = ArmorStandRenderState()
        s.entityType = net.minecraft.world.entity.EntityTypes.ARMOR_STAND
        s.nameTag = net.minecraft.network.chat.Component.literal("NPC")
        s.headItem.newLayer().setupSpecialModel(head, info)
        s.shadowPieces += EntityRenderState.ShadowPiece(0f, 0f, 0f, net.minecraft.world.phys.shapes.Shapes.block(), 0.5f)
        return s
    }

    // every vanilla state class keys from a fresh instance, and nothing outside the owned closure is ever walked
    @Test fun walkStaysInsideOwnedObjects() {
        boot()
        StateKey.WALKED.clear()
        val states = ArrayList<Any>()
        for (c in scan.closure) {
            val k = cls(c)
            if (!EntityRenderState::class.java.isAssignableFrom(k) || java.lang.reflect.Modifier.isAbstract(k.modifiers)) continue
            val ctor = k.constructors.singleOrNull { it.parameterCount == 0 } ?: continue
            states += ctor.newInstance()
        }
        assertTrue(states.size > 80, "${states.size} states")
        states += playerHeadStand()
        for (s in states) assertNotEquals(-2, cmp(s, false), s.javaClass.simpleName)
        val outside = StateKey.WALKED.filter { it.name.replace('.', '/') !in scan.closure && !flat(it) }
        assertTrue(outside.isEmpty(), "walked outside the owned closure: $outside")
        for (gone in listOf("PlayerSkinRenderCache", "RenderType", "RenderSetup", "PlayerHeadSpecialRenderer", "EntityType", "TagKey", "EntityDimensions")) {
            assertTrue(StateKey.WALKED.none { it.simpleName == gone }, gone)
        }
    }

    // before (type heuristic, headless, borrowed references not populated by a running client): Zombie 69 nodes, player-head stand
    // 94 nodes with a never-equal slot, 19 classes walked (RenderType, RenderSetup, PlayerSkinRenderCache, EntityType, ...)
    @Test fun nodeCountsBoundedByOwnedGraph() {
        boot()
        val zombie = ZombieRenderState().also { it.entityType = net.minecraft.world.entity.EntityTypes.ZOMBIE }
        val avatar = net.minecraft.client.renderer.entity.state.AvatarRenderState().also { it.entityType = net.minecraft.world.entity.EntityTypes.PLAYER }
        val stand = playerHeadStand()
        val frame = net.minecraft.client.renderer.entity.state.ItemFrameRenderState()
        val counts = listOf(zombie, avatar, stand, frame).associate { it.javaClass.simpleName to nodes(it) }
        println("walk nodes per compare (walked, borrowed): $counts")
        // zombie: 3 item states (head, hands) x (state, live layer prefix: empty) + the shadow list; the stand's head adds its one live
        // layer and that layer's Matrix4f. Before StateOwnership.BOUNDS every item state also walked its stale first layer (13/17/14/8).
        assertEquals(mapOf("ZombieRenderState" to 7L, "AvatarRenderState" to 9L, "ArmorStandRenderState" to 10L, "ItemFrameRenderState" to 6L),
            counts.mapValues { it.value.first })
        assertEquals(counts["ZombieRenderState"]!!.first, nodes(zombie).first, "a walk is a function of the owned graph")
    }

    @Test fun inPlaceMutationOfOwnedObjectsDetected() {
        boot()
        val warden = net.minecraft.client.renderer.entity.state.WardenRenderState()
        cmp(warden, false)
        assertEquals(-1, cmp(warden))
        warden.roarAnimationState.start(10)
        assertNotEquals(-1, cmp(warden), "AnimationState refilled in place")
        assertEquals(-1, cmp(warden))

        val z = ZombieRenderState()
        cmp(z, false)
        val layer = z.headItem.newLayer()
        assertNotEquals(-1, cmp(z), "new layer")
        assertEquals(-1, cmp(z))
        layer.setLocalTransform(org.joml.Matrix4f().translate(1f, 0f, 0f))
        assertNotEquals(-1, cmp(z), "owned Matrix4f set in place")
        assertEquals(-1, cmp(z))
        layer.tintLayers().add(0xFF00FF)
        assertNotEquals(-1, cmp(z), "owned tint list")
        assertEquals(-1, cmp(z))
        z.shadowPieces += EntityRenderState.ShadowPiece(0f, 0f, 0f, net.minecraft.world.phys.shapes.Shapes.block(), 1f)
        assertNotEquals(-1, cmp(z), "owned list grew")
        assertEquals(-1, cmp(z))
        val leash = EntityRenderState.LeashState()
        z.leashStates = arrayListOf(leash)
        assertNotEquals(-1, cmp(z))
        assertEquals(-1, cmp(z))
        leash.startBlockLight = 7
        assertNotEquals(-1, cmp(z), "owned element field")
        assertEquals(-1, cmp(z))

        val wither = net.minecraft.client.renderer.entity.state.WitherRenderState()
        cmp(wither, false)
        wither.xHeadRots[1] = 0.5f
        assertNotEquals(-1, cmp(wither), "owned array element")

        val frame = net.minecraft.client.renderer.entity.state.ItemFrameRenderState()
        cmp(frame, false)
        val deco = net.minecraft.client.renderer.state.MapRenderState.MapDecorationRenderState()
        frame.mapRenderState.decorations += deco
        assertNotEquals(-1, cmp(frame))
        assertEquals(-1, cmp(frame))
        deco.x = 3
        assertNotEquals(-1, cmp(frame), "owned decoration refilled")
    }

    @Test fun borrowedReferencesByIdentityNeverFollowed() {
        boot()
        val s = playerHeadStand()
        cmp(s, false)
        assertEquals(-1, cmp(s))
        val info = net.minecraft.client.renderer.PlayerSkinRenderCache.RenderInfo::class.java.getDeclaredField("itemRenderType").also { it.isAccessible = true }
        val layers = net.minecraft.client.renderer.item.ItemStackRenderState::class.java.getDeclaredField("layers").also { it.isAccessible = true }.get(s.headItem) as Array<*>
        val arg = net.minecraft.client.renderer.item.ItemStackRenderState.LayerRenderState::class.java.getDeclaredField("argumentForSpecialRendering")
            .also { it.isAccessible = true }.get(layers[0])!!
        info.set(arg, null)
        assertEquals(-1, cmp(s), "a memo inside a borrowed argument is not part of the state")
        s.nameTag = net.minecraft.network.chat.Component.literal("NPC")
        assertNotEquals(-1, cmp(s), "another component instance")
        assertEquals(-1, cmp(s))
        s.entityType = net.minecraft.world.entity.EntityTypes.ZOMBIE
        assertNotEquals(-1, cmp(s), "entity type swapped")
        assertEquals(-1, cmp(s))
        s.passengerOffset = Vec3(1.0, 2.0, 3.0)
        assertNotEquals(-1, cmp(s))
        s.passengerOffset = Vec3(1.0, 2.0, 3.0)
        assertEquals(-1, cmp(s), "reference-free values by content")
        s.passengerOffset = Vec3(1.0, 2.0, 4.0)
        assertNotEquals(-1, cmp(s))
    }

    class ModState : ZombieRenderState() {
        @JvmField var modRef: Any? = null
        @JvmField var modCount = 0
    }

    // a field the table doesn't know: primitives keyed, references only while null (else unkeyable: vanilla path)
    @Test fun unknownFieldsAreSafe() {
        val s = ModState()
        cmp(s, false)
        assertEquals(-1, cmp(s))
        s.modCount = 2
        assertNotEquals(-1, cmp(s))
        assertEquals(-1, cmp(s))
        s.modRef = Any()
        assertEquals(-2, cmp(s))
        s.modRef = null
        assertNotEquals(-2, cmp(s, false))
        assertEquals(-1, cmp(s))
    }

    @Test fun liveReferenceNeverEqual() {
        boot()
        val s = net.minecraft.client.renderer.entity.state.FallingBlockRenderState()
        cmp(s, false)
        assertNotEquals(-1, cmp(s))
        assertNotEquals(-1, cmp(s), "light engine is live")
    }

    // StateOwnership.IMMUTABLE_TYPES: each one reviewed here as immutable by type (not by how vanilla happens to use it)
    @Test fun immutableTypesReviewed() {
        for (t in StateOwnership.IMMUTABLE_TYPES) {
            val review = REVIEW[t] ?: fail("$t not reviewed")
            assertTrue(review.first == RECORD || review.first == IDENTITY, t)
            assertTrue(!cls(t).isInterface, "$t: an interface admits mutable implementations")
        }
    }

    // ItemStackRenderState as Polydium's MixinGuiItemBakeState leaves it: polydium$glintSprite (a TextureAtlasSprite, set on every
    // enchanted flat item's update and never cleared) next to vanilla's fields
    class GlintItemState : net.minecraft.client.renderer.item.ItemStackRenderState() {
        @JvmField var glintSprite: net.minecraft.client.renderer.texture.TextureAtlasSprite? = null
        @JvmField var bakedBits = 0
    }

    // an unknown owned field below the top level (Fabric's LayerRenderState.mutableMesh shape: allocated once, cleared in place)
    class MeshItemState : net.minecraft.client.renderer.item.ItemStackRenderState() {
        @JvmField var mesh: Any? = null
    }

    private val unsafe by lazy { sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").also { it.isAccessible = true }.get(null) as sun.misc.Unsafe }

    private fun sprite() = unsafe.allocateInstance(net.minecraft.client.renderer.texture.TextureAtlasSprite::class.java) as net.minecraft.client.renderer.texture.TextureAtlasSprite

    private fun avatarHolding(item: net.minecraft.client.renderer.item.ItemStackRenderState): net.minecraft.client.renderer.entity.state.AvatarRenderState {
        val s = net.minecraft.client.renderer.entity.state.AvatarRenderState()
        net.minecraft.client.renderer.entity.state.ArmedEntityRenderState::class.java.getDeclaredField("rightHandItemState").also { it.isAccessible = true }.set(s, item)
        item.newLayer()
        return s
    }

    // the in-game Avatar unkeyable ("rightHandItemState:ItemStackRenderState"): a mod-added field of an immutable type is borrowed
    @Test fun modFieldOfImmutableTypeIsBorrowed() {
        val f = GlintItemState::class.java.getDeclaredField("glintSprite")
        assertEquals(StateOwnership.BORROWED, StateOwnership.mode(f))
        assertEquals(StateOwnership.UNKNOWN, StateOwnership.mode(MeshItemState::class.java.getDeclaredField("mesh")))
        val item = GlintItemState()
        val s = avatarHolding(item)
        val a = sprite()
        item.glintSprite = a
        item.bakedBits = 2
        cmp(s, false)
        assertEquals(-1, cmp(s), "unchanged with the glint sprite set")
        item.glintSprite = sprite()
        assertNotEquals(-1, cmp(s), "another sprite")
        assertNotEquals(-2, cmp(s, false))
        assertEquals(-1, cmp(s))
    }

    @Test fun unknownTopLevelFieldStopsBeforeTheWalk() {
        val s = ModState()
        s.rightHandItemState.newLayer()
        s.headItem.newLayer()
        cmp(s, false)
        s.modRef = Any()
        val was = LiveStateStats.timed
        LiveStateStats.timed = true
        try {
            val a = StateKey.walkStats(s.javaClass)
            assertEquals(-2, cmp(s))
            val b = StateKey.walkStats(s.javaClass)
            assertEquals(0L, (b[1] - a[1]) + (b[2] - a[2]), "nothing walked or hashed before the unknown field")
        } finally {
            LiveStateStats.timed = was
        }
    }

    @Test fun unknownNestedFieldEndsTheWalkAndIsNamed() {
        val item = MeshItemState()
        val s = avatarHolding(item)
        val (walked, borrowed) = nodes(s)
        item.mesh = Any()
        val was = LiveStateStats.timed
        LiveStateStats.timed = true
        try {
            val a = StateKey.walkStats(s.javaClass)
            assertEquals(-2, cmp(s))
            val b = StateKey.walkStats(s.javaClass)
            assertTrue((b[1] - a[1]) + (b[2] - a[2]) < walked + borrowed, "the walk stops at the unknown field")
            assertEquals("rightHandItemState.mesh:Object", StateKey.culprit(StateKey.planOf(s.javaClass)!!, s))
        } finally {
            LiveStateStats.timed = was
        }
        item.mesh = null
        assertNotEquals(-2, cmp(s, false))
        assertEquals(-1, cmp(s))
    }
}
