package org.apache.dubbo.remoting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.Delayed;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 时间轮定时器 — 高效的延迟任务调度。
 *
 * 原理：
 *   一个环形数组（wheel），每个槽（tick）代表一个时间间隔。
 *   一个指针（tick）每 tickDuration 转一格。
 *   任务根据延迟时间放到对应的槽里，指针转到该槽时执行。
 *
 * 为什么用时间轮而不是 ScheduledThreadPoolExecutor？
 *   - 时间轮：添加/取消 O(1)，适合大量短延迟任务
 *   - ScheduledThreadPoolExecutor：内部用 DelayQueue（堆），添加 O(log n)
 *   - Dubbo 每个 RPC 请求都要注册一个超时任务，量大，所以用时间轮
 *
 * 对应 Netty 源码：io.netty.util.HashedWheelTimer（简化版）
 */
public class HashedWheelTimer {

    private static final Logger logger = LoggerFactory.getLogger(HashedWheelTimer.class);

    /** 每一格的时间长度（毫秒） */
    private final long tickDuration;

    /** 时间轮的槽数 */
    private final int wheelSize;

    /** 时间轮数组：每个槽是一个 Set<HashedWheelTimeout> */
    private final Set<HashedWheelTimeout>[] wheel;

    /** 当前指针位置 */
    private final AtomicLong tick = new AtomicLong(0);

    /** 指针线程 */
    private final Thread workerThread;

    /** 是否已启动 */
    private final AtomicBoolean started = new AtomicBoolean(false);

    /** 待加入时间轮的任务队列（并发安全） */
    private final DelayQueue<HashedWheelTimeout> pendingTimeouts = new DelayQueue<>();

    /** 是否已停止 */
    private volatile boolean stopped;

    /**
     * @param tickDuration 每格的时间长度
     * @param unit         时间单位
     * @param wheelSize    槽数（必须是 2 的幂）
     */
    @SuppressWarnings("unchecked")
    public HashedWheelTimer(long tickDuration, TimeUnit unit, int wheelSize) {
        this.tickDuration = unit.toMillis(tickDuration);
        this.wheelSize = wheelSize;
        this.wheel = new Set[wheelSize];
        for (int i = 0; i < wheelSize; i++) {
            wheel[i] = new HashSet<>();
        }

        this.workerThread = new Thread(this::run, "dubbo-timeout-timer");
        workerThread.setDaemon(true);
    }

    /**
     * 添加一个超时任务
     *
     * @param task    超时时执行的任务
     * @param timeout 超时时间（毫秒）
     * @return Timeout 对象，可用于取消
     */
    public Timeout addTimeout(Runnable task, long timeout) {
        if (timeout <= 0) {
            task.run();
            return null;
        }

        // 确保 timer 已启动
        start();

        // 计算需要多少个 tick
        long totalTicks = timeout / tickDuration;
        // 当前 tick + 延迟 tick = 目标 tick
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);

        HashedWheelTimeout timeoutObj = new HashedWheelTimeout(task, deadline, totalTicks);
        pendingTimeouts.add(timeoutObj);
        return timeoutObj;
    }

    private void start() {
        if (started.compareAndSet(false, true)) {
            workerThread.start();
        }
    }

    /**
     * 指针线程的核心循环
     */
    private void run() {
        long startTime = System.nanoTime();
        while (!stopped) {
            // 等待到下一个 tick
            long currentTime = System.nanoTime();
            long elapsed = currentTime - startTime;
            long sleepTimeMs = tickDuration - (elapsed / 1000000) % tickDuration;

            try {
                Thread.sleep(sleepTimeMs);
            } catch (InterruptedException e) {
                if (stopped) break;
            }

            // 取出当前 tick 对应的槽
            int idx = (int) (tick.getAndIncrement() % wheelSize);
            Set<HashedWheelTimeout> bucket = wheel[idx];

            // 从 DelayQueue 中取出所有已到期的任务，分配到对应槽
            // 注意：简化版直接把任务放到当前槽，精确版会根据 remainingTicks 分配
            // 这里采用简化策略：所有任务直接放到当前槽（因为我们只用超时检测，不需要精确到哪个槽）
            pendingTimeouts.drainTo(bucket, 100000);

            // 执行当前槽中所有到期的任务
            Set<HashedWheelTimeout> expired = new HashSet<>();
            for (HashedWheelTimeout t : bucket) {
                if (t.isExpired()) {
                    expired.add(t);
                }
            }
            bucket.removeAll(expired);
            for (HashedWheelTimeout t : expired) {
                try {
                    t.run();
                } catch (Throwable e) {
                    logger.warn("An exception was thrown by timer task", e);
                }
            }
        }
    }

    public void stop() {
        stopped = true;
        workerThread.interrupt();
    }

    /**
     * 超时任务的包装
     */
    private static class HashedWheelTimeout implements Timeout, Delayed {
        private final Runnable task;
        private final long deadline;  // 纳秒
        private final long totalTicks;
        private volatile boolean cancelled;
        private volatile boolean expired;

        HashedWheelTimeout(Runnable task, long deadline, long totalTicks) {
            this.task = task;
            this.deadline = deadline;
            this.totalTicks = totalTicks;
        }

        @Override
        public boolean isExpired() {
            return !cancelled && System.nanoTime() >= deadline;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void cancel() {
            cancelled = true;
        }

        public void run() {
            if (!cancelled && !expired) {
                expired = true;
                task.run();
            }
        }

        @Override
        public long getDelay(TimeUnit unit) {
            return unit.convert(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        }

        @Override
        public int compareTo(Delayed o) {
            return Long.compare(this.getDelay(TimeUnit.NANOSECONDS), o.getDelay(TimeUnit.NANOSECONDS));
        }
    }

    /**
     * 超时任务句柄 — 可用于取消
     */
    public interface Timeout {
        boolean isExpired();
        boolean isCancelled();
        void cancel();
    }
}
