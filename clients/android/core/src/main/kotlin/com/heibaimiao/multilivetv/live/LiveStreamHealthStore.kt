package com.heibaimiao.multilivetv.live

class LiveStreamHealthStore {
    private val lock = Any()
    private val cooldownUntilByUrl = mutableMapOf<String, Long>()

    fun recordFailure(url: String, atMillis: Long = System.currentTimeMillis()) {
        val key = key(url)
        if (key.isEmpty()) return
        synchronized(lock) {
            cooldownUntilByUrl[key] = atMillis + COOLDOWN_MS
        }
    }

    fun recordSuccess(url: String) {
        clear(url)
    }

    fun clear(url: String) {
        synchronized(lock) { cooldownUntilByUrl.remove(key(url)) }
    }

    fun clear(urls: Iterable<String>) {
        synchronized(lock) {
            urls.forEach { cooldownUntilByUrl.remove(key(it)) }
        }
    }

    fun shouldAttempt(url: String, atMillis: Long = System.currentTimeMillis()): Boolean {
        val until = synchronized(lock) { cooldownUntilByUrl[key(url)] } ?: return true
        return atMillis >= until
    }

    fun reset() {
        synchronized(lock) { cooldownUntilByUrl.clear() }
    }

    companion object {
        const val COOLDOWN_MS = 60 * 60 * 1000L
        val shared = LiveStreamHealthStore()

        fun key(url: String): String = LivePlayback.stripSourceTag(url).trim()
    }
}
