package io.github.mangi.eta.agent.accessibility

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** 查询超时不能中断 Binder；旧查询退出前拒绝同屏新查询，允许不同屏幕独立读取。仅运行无副作用读取。 */
internal class AccessibilityQueryExecutor : AutoCloseable {
    sealed interface Result<out T> {
        data class Completed<T>(val value: T) : Result<T>
        data class Failed(val error: Throwable) : Result<Nothing>
        data object Busy : Result<Nothing>
        data object TimedOut : Result<Nothing>
        data object Closed : Result<Nothing>
    }

    // 物理主屏、Eta 本地虚拟屏和两块 PC 虚拟屏。屏幕销毁后 ID 不复用，禁止按 ID 常驻线程。
    private val activeDisplays = mutableSetOf<Int>()
    private val capacity = 4
    private val closed = AtomicBoolean(false)
    private class QueryContext(val isActive: () -> Boolean) {
        val cancelled = AtomicBoolean(false)
    }
    private val currentQuery = ThreadLocal<QueryContext>()
    private val executor = ThreadPoolExecutor(
        capacity,
        capacity,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(capacity),
        { runnable -> Thread(runnable, "agent-accessibility-query").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    fun <T> query(
        timeoutMillis: Long,
        displayId: Int = 0,
        isActive: () -> Boolean = { true },
        block: () -> T,
    ): Result<T> {
        if (closed.get()) return Result.Closed
        if (Thread.currentThread().isInterrupted) return Result.TimedOut
        synchronized(activeDisplays) {
            if (activeDisplays.size >= capacity || !activeDisplays.add(displayId)) return Result.Busy
        }
        val context = QueryContext(isActive)
        val task = FutureTask {
            currentQuery.set(context)
            try {
                ensureActive()
                block().also { ensureActive() }
            } finally {
                currentQuery.remove()
                synchronized(activeDisplays) { activeDisplays.remove(displayId) }
            }
        }
        try {
            executor.execute(task)
        } catch (_: RejectedExecutionException) {
            synchronized(activeDisplays) { activeDisplays.remove(displayId) }
            return if (closed.get()) Result.Closed else Result.Busy
        }
        return try {
            val result = task.get(timeoutMillis.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            if (closed.get()) Result.Closed else Result.Completed(result)
        } catch (_: TimeoutException) {
            context.cancelled.set(true)
            Result.TimedOut
        } catch (_: InterruptedException) {
            context.cancelled.set(true)
            Thread.currentThread().interrupt()
            Result.TimedOut
        } catch (error: ExecutionException) {
            if (error.cause is CancellationException) Result.TimedOut else Result.Failed(error.cause ?: error)
        }
    }

    /** 当前 Binder 返回后，遍历必须在下一次远端读取前检查取消；不依赖 interrupt 能中断 Binder。 */
    fun ensureActive() {
        val context = currentQuery.get() ?: return
        if (closed.get() || context.cancelled.get() || !context.isActive() || Thread.currentThread().isInterrupted) {
            throw CancellationException("Accessibility query expired")
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) executor.shutdownNow()
    }
}
