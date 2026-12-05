package com.adm.events.core

inline fun <T : Any> T.listen(noinline want: (() -> Boolean)? = null, noinline off: (() -> Unit)? = null, block: T.() -> Unit) {
    block()
    if (want == null) EventBus.subscribe(this) else SubscribeWhile.add(this, off, want)
}
