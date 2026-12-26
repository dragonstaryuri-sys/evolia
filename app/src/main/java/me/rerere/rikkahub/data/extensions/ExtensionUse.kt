package me.rerere.rikkahub.data.extensions

/** Main-process readers are independent across apps. Never wait for a user gesture or a script under a lock. */
internal object ExtensionUse {
    private val active = mutableMapOf<String, Int>()
    class Lease internal constructor(private val appId: String) : AutoCloseable {
        private var closed = false
        override fun close() = synchronized(ExtensionUse) {
            if (!closed) {
                closed = true
                val count = active.getValue(appId)
                if (count > 1) active[appId] = count - 1 else active.remove(appId)
            }
        }
    }

    @Synchronized fun read(appId: String): Lease? {
        val count = active[appId] ?: 0
        if (count < 0) return null
        active[appId] = count + 1
        return Lease(appId)
    }

    @Synchronized fun write(appId: String): Lease? {
        if (appId in active) return null
        active[appId] = -1
        return Lease(appId)
    }
}
