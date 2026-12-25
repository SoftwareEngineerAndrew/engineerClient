package adm.line

@PublishedApi
internal object Bus {
    fun wants(c: Class<*>) = false
    fun post(e: Any) {}
}
