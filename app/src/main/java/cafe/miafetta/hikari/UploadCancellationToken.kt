package cafe.miafetta.hikari

class UploadCancelledException : RuntimeException("Upload cancelled")

class UploadCancellationToken {
    private val lock = Any()

    @Volatile
    private var cancelled = false

    private val listeners = linkedSetOf<() -> Unit>()

    val isCancelled: Boolean
        get() = cancelled

    fun cancel() {
        val toInvoke: List<() -> Unit> = synchronized(lock) {
            if (cancelled) {
                return
            }
            cancelled = true
            val snapshot = listeners.toList()
            listeners.clear()
            snapshot
        }
        toInvoke.forEach { listener ->
            runCatching { listener() }
        }
    }

    fun onCancel(listener: () -> Unit): () -> Unit {
        val invokeNow = synchronized(lock) {
            if (cancelled) {
                true
            } else {
                listeners.add(listener)
                false
            }
        }
        if (invokeNow) {
            runCatching { listener() }
            return {}
        }
        return {
            synchronized(lock) {
                listeners.remove(listener)
            }
        }
    }
}
