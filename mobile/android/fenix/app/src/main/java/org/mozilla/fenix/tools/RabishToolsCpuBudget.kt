/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * CPU budget for Rabish Tools internal work.
 * Keeps one logical processor free for GeckoView, rendering and Android UI whenever possible.
 * This is a worker-pool limit, not a promise of exclusive hardware CPU allocation.
 */
internal object RabishToolsCpuBudget {
    val availableCores: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    val reservedCores: Int = if (availableCores > 1) 1 else 0
    val workerCount: Int = (availableCores - reservedCores).coerceAtLeast(1)

    private val threadIds = AtomicInteger(1)
    private val threadFactory = ThreadFactory { task ->
        Thread(task, "Rabish-Tools-CPU-${threadIds.getAndIncrement()}").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }

    // A bounded queue prevents a burst of previews/tasks from growing memory without limit.
    private val executor = ThreadPoolExecutor(
        workerCount,
        workerCount,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(16),
        threadFactory,
        ThreadPoolExecutor.AbortPolicy(),
    ).apply {
        allowCoreThreadTimeOut(false)
    }

    val dispatcher = executor.asCoroutineDispatcher()

    val queuedTaskCount: Int
        get() = executor.queue.size

    val activeTaskCount: Int
        get() = executor.activeCount
}
