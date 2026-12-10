package com.adm.features

@ConsistentCopyVisibility
data class Category private constructor(val name: String, val x: Int, val y: Int) {
    companion object {

        val categories: LinkedHashMap<String, Category> = linkedMapOf()

        @JvmField
        val DUNGEON = custom("Dungeon", 10, 10)
        @JvmField
        val BOSS = custom("Boss", 180, 10)
        @JvmField
        val RENDER = custom("Render", 350, 10)
        @JvmField
        val SKYBLOCK = custom("Skyblock",520, 10)
        @JvmField
        val NETHER = custom("Nether",690, 10)
        @JvmField
        val M4 = custom("M4", 860, 10)

        fun custom(name: String, x: Int, y: Int): Category = categories.getOrPut(name) { Category(name, x, y) }
    }
}