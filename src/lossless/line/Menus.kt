package adm.line

import adm.line.Encoder.raw
import adm.line.Values.item
import adm.line.Values.json
import adm.line.Values.text
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.*
import net.minecraft.world.item.trading.MerchantOffers

data class Window(val id: Int, val type: String, val title: Text) : Event
class Contents(val id: Int, val state: Int, val items: List<Item?>, val carried: Item?) : Event
data class SlotSet(val id: Int, val slot: Int, val state: Int, val item: Item?) : Event
data class WindowData(val id: Int, val property: Int, val value: Int) : Event
data class Close(val id: Int, val sent: Boolean) : Event
data class Click(val id: Int, val state: Int, val slot: Int, val button: Int, val input: String, val changed: Map<Int, String>, val carried: String) : Event
data class Button(val id: Int, val button: Int) : Event
data class SignEdit(val x: Int, val y: Int, val z: Int, val front: Boolean) : Event
data class Book(val hand: String) : Event
data class Offers(val id: Int, val offers: String, val level: Int, val xp: Int, val progress: Boolean, val restock: Boolean) : Event
data class MountScreen(val id: Int, val columns: Int, val entity: Int) : Event
data class Trade(val index: Int) : Event
data class SlotToggle(val window: Int, val slot: Int, val on: Boolean) : Event

interface Menus : Family {
    override fun handleOpenScreen(p: ClientboundOpenScreenPacket) {
        if (MenuLog.openScreen(p)) Encoder.claim()
        raw { Window(p.getContainerId(), BuiltInRegistries.MENU.getKey(p.getType()).toString(), text(p.getTitle())) }
    }
    override fun handleContainerContent(p: ClientboundContainerSetContentPacket) {
        if (MenuLog.setContent(p)) Encoder.claim()
        raw { Contents(p.containerId(), p.stateId(), p.items().map(::item), item(p.carriedItem())) }
    }
    override fun handleContainerSetSlot(p: ClientboundContainerSetSlotPacket) {
        if (MenuLog.setSlot(p)) Encoder.claim()
        raw { SlotSet(p.getContainerId(), p.getSlot(), p.getStateId(), item(p.getItem())) }
    }
    override fun handleContainerSetData(p: ClientboundContainerSetDataPacket) = raw { WindowData(p.getContainerId(), p.getId(), p.getValue()) }
    override fun handleContainerClose(p: ClientboundContainerClosePacket) {
        if (MenuLog.close(p.getContainerId(), false, p)) Encoder.claim()
        raw { Close(p.getContainerId(), false) }
    }
    override fun handleOpenSignEditor(p: ClientboundOpenSignEditorPacket) = raw { p.pos().let { SignEdit(it.x, it.y, it.z, p.slot().name == "FRONT") } }
    override fun handleOpenBook(p: ClientboundOpenBookPacket) = raw { Book(p.hand().name) }
    override fun handleMerchantOffers(p: ClientboundMerchantOffersPacket) = raw { Offers(p.getContainerId(), json(MerchantOffers.CODEC, p.getOffers()), p.getVillagerLevel(), p.getVillagerXp(), p.showProgress(), p.canRestock()) }
    override fun handleMountScreenOpen(p: ClientboundMountScreenOpenPacket) = raw { MountScreen(p.getContainerId(), p.getInventoryColumns(), p.getEntityId()) }

    override fun handleContainerClick(p: ServerboundContainerClickPacket) {
        if (Rooms.on && p.containerId() >= 0) Encoder.emitTs()
        if (MenuLog.click(p)) Encoder.claim()
        raw {
            Click(p.containerId(), p.stateId(), p.slotNum().toInt(), p.buttonNum().toInt(), p.containerInput().name,
                p.changedSlots().int2ObjectEntrySet().associate { it.intKey to it.value.toString() }, p.carriedItem().toString())
        }
    }
    override fun handleContainerButtonClick(p: ServerboundContainerButtonClickPacket) = raw { Button(p.containerId(), p.buttonId()) }
    override fun handleContainerClose(p: ServerboundContainerClosePacket) {
        if (MenuLog.close(p.getContainerId(), true, p)) Encoder.claim()
        raw { Close(p.getContainerId(), true) }
    }
    override fun handleSelectTrade(p: ServerboundSelectTradePacket) = raw { Trade(p.getItem()) }
    override fun handleContainerSlotStateChanged(p: ServerboundContainerSlotStateChangedPacket) = raw { SlotToggle(p.containerId(), p.slotId(), p.newState()) }
}
