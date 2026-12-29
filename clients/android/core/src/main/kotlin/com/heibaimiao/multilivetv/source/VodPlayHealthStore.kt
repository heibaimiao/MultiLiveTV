package com.heibaimiao.multilivetv.source

data class VodPlayRuntimeStatus(
    val healthy: Boolean = true,
    val failCount: Int = 0,
    val cooldownUntilMillis: Long? = null,
) {
    companion object {
        val initial = VodPlayRuntimeStatus()
    }
}

class VodPlayHealthStore {
    private val lock = Any()
    private val statusBySourceId = mutableMapOf<Int, VodPlayRuntimeStatus>()

    fun status(sourceId: Int): VodPlayRuntimeStatus = synchronized(lock) {
        statusBySourceId[sourceId] ?: VodPlayRuntimeStatus.initial
    }

    fun recordSuccess(sourceId: Int, atMillis: Long = System.currentTimeMillis()) {
        if (sourceId == 0) return
        synchronized(lock) {
            statusBySourceId[sourceId] = VodPlayRuntimeStatus(
                healthy = true,
                failCount = 0,
                cooldownUntilMillis = null,
            )
        }
    }

    fun recordFailure(sourceId: Int, atMillis: Long = System.currentTimeMillis()) {
        if (sourceId == 0) return
        synchronized(lock) {
            val current = statusBySourceId[sourceId] ?: VodPlayRuntimeStatus.initial
            val failCount = current.failCount + 1
            val unhealthy = failCount >= FAILURE_THRESHOLD
            statusBySourceId[sourceId] = VodPlayRuntimeStatus(
                healthy = !unhealthy,
                failCount = failCount,
                cooldownUntilMillis = if (unhealthy) atMillis + COOLDOWN_MS else current.cooldownUntilMillis,
            )
        }
    }

    fun playScore(sourceId: Int, atMillis: Long = System.currentTimeMillis()): Int {
        val s = status(sourceId)
        if (s.healthy) return 0
        val until = s.cooldownUntilMillis
        if (until != null && atMillis >= until) return -PROBE_PENALTY
        return -UNHEALTHY_PENALTY
    }

    fun reset() {
        synchronized(lock) { statusBySourceId.clear() }
    }

    companion object {
        const val FAILURE_THRESHOLD = 3
        const val UNHEALTHY_PENALTY = 200
        const val PROBE_PENALTY = 20
        const val COOLDOWN_MS = 60 * 60 * 1000L
        val shared = VodPlayHealthStore()
    }
}
