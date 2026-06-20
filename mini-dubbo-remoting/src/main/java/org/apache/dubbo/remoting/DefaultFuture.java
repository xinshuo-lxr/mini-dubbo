package org.apache.dubbo.remoting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 默认 Future — CompletableFuture + Request/Response ID 匹配 + 超时检测。
 *
 * 工作流程：
 *   1. HeaderExchangeChannel.request() 创建 DefaultFuture，注册到 FUTURES map
 *   2. 通过 HashedWheelTimer 注册超时任务
 *   3. 响应到达时，ClientHandler 调用 DefaultFuture.received() 匹配 ID，complete future
 *   4. 如果超时未收到响应，TimeoutCheckTask 触发，completeExceptionally
 *
 * 对应 Dubbo 源码：org.apache.dubbo.remoting.exchange.support.DefaultFuture
 */
public class DefaultFuture extends CompletableFuture<Object> {

    private static final Logger logger = LoggerFactory.getLogger(DefaultFuture.class);

    /** 请求 ID → Future 映射（响应到达时按 ID 查找） */
    private static final Map<Long, DefaultFuture> FUTURES = new ConcurrentHashMap<>();

    /** 全局超时定时器（单例） */
    private static final HashedWheelTimer TIMEOUT_TIMER = new HashedWheelTimer(30, TimeUnit.MILLISECONDS, 512);

    private final long id;
    private final Channel channel;
    private final int timeout;
    private final long start = System.currentTimeMillis();

    /** 定时器任务句柄（用于取消） */
    private volatile HashedWheelTimer.Timeout timeoutTask;

    public DefaultFuture(Channel channel, long requestId, int timeout) {
        this.channel = channel;
        this.id = requestId;
        this.timeout = timeout;

        // 注册到全局 map
        FUTURES.put(id, this);

        // 注册超时任务
        timeoutTask = TIMEOUT_TIMER.addTimeout(() -> {
            if (!isDone()) {
                completeExceptionally(new TimeoutException(
                        "Request timeout: id=" + id + ", timeout=" + timeout + "ms, elapsed=" + (System.currentTimeMillis() - start) + "ms"));
                FUTURES.remove(id);
                logger.warn("Request timeout: id=" + id);
            }
        }, timeout);
    }

    public long getId() { return id; }

    public Channel getChannel() { return channel; }

    /**
     * 响应到达时调用 — 按 ID 匹配，complete future
     *
     * 对应 Dubbo 源码：DefaultFuture.received()
     */
    public static void received(Channel channel, Response response) {
        DefaultFuture future = FUTURES.remove(response.getId());
        if (future == null) {
            logger.warn("Response received but no matching future: id=" + response.getId());
            return;
        }

        // 取消超时任务
        if (future.timeoutTask != null) {
            future.timeoutTask.cancel();
        }

        // complete future
        if (response.getErrorMsg() != null && !response.getErrorMsg().isEmpty()) {
            future.completeExceptionally(new RuntimeException("RPC failed: " + response.getErrorMsg()));
        } else {
            future.complete(response.getResult());
        }
    }

    /**
     * 连接断开时调用 — fail 所有 pending future
     */
    public static void closeChannel(Channel channel) {
        for (Map.Entry<Long, DefaultFuture> entry : FUTURES.entrySet()) {
            DefaultFuture future = entry.getValue();
            if (future.channel == channel) {
                FUTURES.remove(entry.getKey());
                if (future.timeoutTask != null) {
                    future.timeoutTask.cancel();
                }
                future.completeExceptionally(new RuntimeException("Channel closed: " + channel.getRemoteAddress()));
            }
        }
    }
}
