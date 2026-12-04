package com.adm.events.core

/** Listeners and their place on the bus in one step: [block]'s are called always, or only while [want]; [off] runs as that ends. */
inline fun <T : Any> T.listen(noinline want: (() -> Boolean)? = null, noinline off: (() -> Unit)? = null, block: T.() -> Unit) {
    block()
    if (want == null) EventBus.subscribe(this) else SubscribeWhile.add(this, off, want)
}
