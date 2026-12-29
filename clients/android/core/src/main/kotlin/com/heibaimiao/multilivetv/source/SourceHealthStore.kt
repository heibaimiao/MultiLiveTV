package com.heibaimiao.multilivetv.source

data class SourceRuntimeStatus(
    val healthy: Boolean = true,
    val lastSuccessMillis: Long? = null,
    val lastFailureMillis: Long? = null,
    val errorCount: Int = 0,
    val cooldownUntilMillis: Long? = null,
) {
    companion object {
        val initial = SourceRuntimeStatus()
    }
}

class SourceHealthStore {
    private val lock = Any()
    private val statusByNumericId = mutableMapOf<Int, SourceRuntimeStatus>()

    fun status(numericId: Int): SourceRuntimeStatus = synchronized(lock) {
        statusByNumericId[numericId] ?: SourceRuntimeStatus.initial
    }

    fun recordSuccess(numericId: Int, atMillis: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            statusByNumericId[numericId] = SourceRuntimeStatus(
                healthy = true,
                lastSuccessMillis = atMillis,
                lastFailureMillis = null,
                errorCount = 0,
                cooldownUntilMillis = null,
            )
        }
    }

    fun recordFailure(numericId: Int, atMillis: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val current = statusByNumericId[numericId] ?: SourceRuntimeStatus.initial
            val errorCount = current.errorCount + 1
            val unhealthy = errorCount >= FAILURE_THRESHOLD
            statusByNumericId[numericId] = current.copy(
                errorCount = errorCount,
                lastFailureMillis = atMillis,
                healthy = !unhealthy,
                cooldownUntilMillis = if (unhealthy) atMillis + COOLDOWN_MS else current.cooldownUntilMillis,
            )
        }
    }

    fun shouldCollect(numericId: Int, atMillis: Long = System.currentTimeMillis()): Boolean {
        val s = status(numericId)
        if (s.healthy) return true
        val until = s.cooldownUntilMillis ?: return true
        return atMillis >= until
    }

    fun filterCollectable(
        sources: List<com.heibaimiao.multilivetv.model.Source>,
        atMillis: Long = System.currentTimeMillis(),
    ): List<com.heibaimiao.multilivetv.model.Source> {
        val open = sources.filter { shouldCollect(it.id, atMillis) }
        return open.ifEmpty { sources }
    }

    fun healthScore(numericId: Int, atMillis: Long = System.currentTimeMillis()): Int {
        val s = status(numericId)
        if (s.healthy) {
            if (s.errorCount == 0) return 0
            return -minOf(s.errorCount * 20, UNHEALTHY_PENALTY - 20)
        }
        val until = s.cooldownUntilMillis
        if (until != null && atMillis >= until) return -PROBE_PENALTY
        return -UNHEALTHY_PENALTY
    }

    fun reset() {
        synchronized(lock) { statusByNumericId.clear() }
    }

    companion object {
        const val FAILURE_THRESHOLD = 5
        const val UNHEALTHY_PENALTY = 200
        const val PROBE_PENALTY = 20
        const val COOLDOWN_MS = 60 * 60 * 1000L
        val shared = SourceHealthStore()
    }
}
