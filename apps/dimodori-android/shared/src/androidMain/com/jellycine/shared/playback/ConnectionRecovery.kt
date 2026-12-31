package com.jellycine.shared.playback

import com.jellycine.data.network.ConnectionBinding
import com.jellycine.data.repository.MediaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Main-thread owner: at most one reconnect, invalidated by close or a new player. */
class ConnectionRecovery(
    private val repository: MediaRepository,
    private val scope: CoroutineScope,
    private val onReconnect: () -> Unit,
    private val onUnavailable: () -> Unit,
    private val shouldObserve: () -> Boolean = { true },
    private val isStalled: () -> Boolean = { false },
    private val checkMillis: Long = 5_000L
) {
    private var binding: ConnectionBinding? = null
    private var generation = 0L
    private var monitor: Job? = null
    private var pending: Job? = null
    private var applying = false
    private val attempts = ArrayDeque<Long>()
    private var budgetKey: String? = null
    private var stallRetried = false

    fun start(value: ConnectionBinding?, playbackKey: String? = null) {
        stop()
        binding = value ?: return
        val nextBudget = "${value.accountKey}|$playbackKey"
        if (budgetKey != nextBudget) {
            attempts.clear()
            stallRetried = false
            budgetKey = nextBudget
        }
        monitor = scope.launch {
            var stalledChecks = 0
            while (true) {
                delay(checkMillis)
                if (!shouldObserve()) continue
                stalledChecks = if (isStalled()) stalledChecks + 1 else 0
                if (stalledChecks < STALL_CHECKS) {
                    request(force = false)
                } else {
                    stalledChecks = 0
                    if (!stallRetried) {
                        stallRetried = true
                        request(force = true)
                    } else {
                        onUnavailable()
                        break
                    }
                }
            }
        }
    }

    fun stop() {
        generation++
        binding = null
        monitor?.cancel()
        monitor = null
        if (!applying) pending?.cancel()
        pending = null
    }

    fun retryAfterNetworkError(): Boolean = request(force = true)

    private companion object {
        /** Checks every 5 s: 45 s of uninterrupted buffering. */
        const val STALL_CHECKS = 9
    }

    private fun request(force: Boolean): Boolean {
        val expected = binding ?: return false
        if (pending?.isActive == true) return true
        val owner = generation
        val now = System.nanoTime() / 1_000_000L
        while (attempts.firstOrNull()?.let { now - it > 60_000 } == true) attempts.removeFirst()
        if (attempts.size >= 3) return false
        pending = scope.launch {
            try {
                val next = repository.connectionBinding(force) ?: return@launch
                if (generation != owner || binding != expected || next.accountKey != expected.accountKey ||
                    !repository.isCurrentConnectionAccount(expected.accountKey)) return@launch
                if (next.baseUrl != expected.baseUrl || force) {
                    attempts.addLast(System.nanoTime() / 1_000_000L)
                    applying = true
                    try {
                        // The owner snapshots *current* position/pause/prefs only after the probe.
                        onReconnect()
                    } finally {
                        applying = false
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (force && generation == owner) onUnavailable()
            }
        }
        return true
    }
}
