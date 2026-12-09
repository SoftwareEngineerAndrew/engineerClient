package com.adm.utils

import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.adm.utils.render.CustomRenderType
import net.fabricmc.loader.api.FabricLoader
import net.irisshaders.iris.api.v0.IrisApi
import net.irisshaders.iris.api.v0.IrisProgram
import net.minecraft.client.renderer.rendertype.RenderType

interface IrisCompatability {
    fun registerPipeline(pipeline: RenderPipeline, shaderType: IrisShaderType) {}
    // a shader pack replaces the world pipelines: retained overlays (World Overlays) stay on the old path while one is active
    fun shaderPackInUse(): Boolean = false
    fun registerRenderType(pipeline: RenderType, shaderType: IrisShaderType) {
        registerPipeline(pipeline.pipeline(), shaderType)
    }

    companion object : IrisCompatability by resolve() {
        init {
            registerRenderType(CustomRenderType.LINES_ESP, IrisShaderType.LINES)
            registerRenderType(CustomRenderType.LINES_TRANSLUCENT_ESP, IrisShaderType.LINES)
            registerRenderType(CustomRenderType.QUADS_ESP, IrisShaderType.BASIC)
        }
    }
}

enum class IrisShaderType {
    LINES,
    BASIC,
}

internal object IrisCompatImpl : IrisCompatability {
    private val instance by lazy { IrisApi.getInstance() }

    override fun registerPipeline(pipeline: RenderPipeline, shaderType: IrisShaderType) {
        val type = when (shaderType) {
            IrisShaderType.BASIC -> IrisProgram.BASIC
            IrisShaderType.LINES -> IrisProgram.LINES
        }
        instance.assignPipeline(pipeline, type)
    }

    override fun shaderPackInUse(): Boolean = instance.isShaderPackInUse
}


internal object IrisCompatNoOp : IrisCompatability

fun resolve(): IrisCompatability = if (FabricLoader.getInstance().isModLoaded("iris")) IrisCompatImpl else IrisCompatNoOp