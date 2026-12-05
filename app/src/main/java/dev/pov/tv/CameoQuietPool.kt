package dev.pov.tv

import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A fixed pool that quietly drops work handed to it after it was shut down. A screen shuts its pools in onDestroy,
 * and a delayed callback or a late reply can still try to queue work after that; the standard pools throw
 * RejectedExecutionException then, which crashed a screen that was only closing.
 */
internal fun cameoQuietPool(threads: Int, factory: ThreadFactory = Executors.defaultThreadFactory()): ThreadPoolExecutor =
    ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(), factory,
        ThreadPoolExecutor.DiscardPolicy())
