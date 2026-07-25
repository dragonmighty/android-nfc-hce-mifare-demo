package com.example.nfcpoc.card

internal class PreparedCredentialRegistry<T> {
    private var prepared: T? = null
    private val listeners = linkedSetOf<(T) -> Unit>()

    @Synchronized
    fun current(): T? = prepared

    @Synchronized
    fun observe(listener: (T) -> Unit): Cancellation {
        val current = prepared
        if (current != null) {
            listener(current)
            return Cancellation { }
        }
        listeners += listener
        return Cancellation {
            synchronized(this) {
                listeners -= listener
            }
        }
    }

    @Synchronized
    fun publish(value: T) {
        if (prepared != null) return
        prepared = value
        val pendingListeners = listeners.toList()
        listeners.clear()
        // Publication is not complete until every existing observer has installed the value.
        pendingListeners.forEach { it(value) }
    }
}
