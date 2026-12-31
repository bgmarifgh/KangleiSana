package com.kanglei.sana.player

import com.kanglei.sana.data.remote.StreamingAnalyticsEventDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Non-blocking, non-PII streaming analytics batcher.
 * Records only numeric timings, error categories, and Low Data Mode flags — never signed URLs,
 * tokens, usernames, emails, or device identifiers.
 *
 * Batches flush lazily (every 5 events in standard mode, 10 in Low Data Mode) and silently drop
 * on transient network failure so playback is never stalled or retried indefinitely.
 */
class StreamingAnalyticsReporter(
    private val submitter: suspend (List<StreamingAnalyticsEventDto>) -> Unit,
    private val lowDataModeProvider: () -> Boolean,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val queue = ConcurrentLinkedQueue<StreamingAnalyticsEventDto>()
    private val flushing = AtomicBoolean(false)

    fun record(
        eventType: String,
        startupMs: Long? = null,
        rebufferCount: Int? = null,
        rebufferDurationMs: Long? = null,
        errorCategory: String? = null,
        storageProject: String? = null,
        networkType: String? = null
    ) {
        if (queue.size >= MAX_QUEUE_SIZE) {
            queue.poll()
        }
        queue.offer(
            StreamingAnalyticsEventDto(
                eventType = eventType,
                startupMs = startupMs?.coerceIn(0L, 120_000L),
                rebufferCount = rebufferCount?.coerceIn(0, 1000),
                rebufferDurationMs = rebufferDurationMs?.coerceIn(0L, 600_000L),
                errorCategory = errorCategory?.take(64),
                lowDataMode = lowDataModeProvider(),
                storageProject = storageProject?.take(32),
                networkType = networkType?.take(24),
                occurredAtEpochMs = System.currentTimeMillis()
            )
        )
        val threshold = if (lowDataModeProvider()) LOW_DATA_FLUSH_THRESHOLD else STANDARD_FLUSH_THRESHOLD
        if (queue.size >= threshold) {
            flushAsync()
        }
    }

    fun flushAsync() {
        if (queue.isEmpty()) return
        if (!flushing.compareAndSet(false, true)) return
        scope.launch {
            try {
                val batch = mutableListOf<StreamingAnalyticsEventDto>()
                while (batch.size < MAX_BATCH_SIZE) {
                    val item = queue.poll() ?: break
                    batch.add(item)
                }
                if (batch.isNotEmpty()) {
                    runCatching { submitter(batch) }
                }
            } finally {
                flushing.set(false)
            }
        }
    }

    companion object {
        const val EVENT_STARTUP = "STARTUP"
        const val EVENT_BUFFERING = "BUFFERING"
        const val EVENT_ERROR = "ERROR"
        const val EVENT_URL_REFRESH = "URL_REFRESH"
        const val EVENT_RECOVERY = "RECOVERY"
        private const val MAX_QUEUE_SIZE = 100
        private const val MAX_BATCH_SIZE = 20
        private const val STANDARD_FLUSH_THRESHOLD = 5
        private const val LOW_DATA_FLUSH_THRESHOLD = 10
    }
}
