package com.engineerclient.skyblock

import com.adm.features.impl.skyblock.LoadoutPets
import net.minecraft.SharedConstants
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LoadoutPetsTest {
    @BeforeTest fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach { it.apply() }
    }

    private fun loadout(name: String, pet: String) = ItemStack(Items.PLAYER_HEAD).also {
        it.set(DataComponents.CUSTOM_NAME, Component.literal("§r§a$name"))
        it.set(DataComponents.LORE, ItemLore(listOf("§r§7Helmet: §r§dRenowned Racing Helmet", "", "§r§7Pet: $pet", "§r§7HOTM: §r§8None").map { l -> Component.literal(l) }))
    }

    private val pets get() = LoadoutPets().also {
        it.see(loadout("Phoenix terms", "§r§7[Lvl 100] §r§5Phoenix"))
        it.see(loadout("Cat terms", "§r§7[Lvl 100] §r§6Black Cat§r§5 ✦"))
        it.see(loadout("No pet", "§r§8None"))
    }

    @Test fun equippingALoadoutGivesItsPet() {
        assertEquals("§7[Lvl 100] §r§6Black Cat§r§5 ✦", pets.equipped("You equipped Cat terms!"))
        assertEquals("§7[Lvl 100] §r§5Phoenix", pets.equipped("You equipped Phoenix terms!"))
    }

    @Test fun otherLinesChangeNothing() {
        assertNull(pets.equipped("Cat terms is already equipped!"))
        assertNull(pets.equipped("You equipped No pet!"))
        assertNull(pets.equipped("You equipped Armor Set 1!"))
    }

    @Test fun anEditedLoadoutGivesItsNewPet() {
        val p = pets
        p.see(loadout("Phoenix terms", "§r§7[Lvl 100] §r§6Golden Dragon"))
        assertEquals("§7[Lvl 100] §r§6Golden Dragon", p.equipped("You equipped Phoenix terms!"))
    }
}
