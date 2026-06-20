package org.apache.dubbo.remoting.exchange;

import org.apache.dubbo.remoting.Channel;
import org.apache.dubbo.remoting.DefaultFuture;
import org.apache.dubbo.remoting.Request;
import org.apache.dubbo.remoting.Response;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;

/**
 * Header 交换通道 — 装饰器模式，包装底层 Channel，提供 Request/Response 语义。
 *
 * 核心逻辑：
 *   request() → 创建 Request（带唯一 ID）→ 创建 DefaultFuture → 发送到 raw channel → 返回 future
 *   响应到达时 → ClientHandler 调用 DefaultFuture.received() → future.complete()
 *   超时 → HashedWheelTimer 触发 → future.completeExceptionally()
 *
 * 对应 Dubbo 源码：org.apache.dubbo.remoting.exchange.support.header.HeaderExchangeChannel
 */
public class HeaderExchangeChannel implements ExchangeChannel {

    private static final int DEFAULT_TIMEOUT = 3000;

    private final Channel channel;

    public HeaderExchangeChannel(Channel channel) {
        this.channel = channel;
    }

    @Override
    public CompletableFuture<Object> request(Object request) throws Exception {
        return request(request, DEFAULT_TIMEOUT);
    }

    @Override
    public CompletableFuture<Object> request(Object request, int timeout) throws Exception {
        Request req;
        if (request instanceof Request) {
            req = (Request) request;
        } else {
            req = new Request();
            req.setData(request);
        }

        // 创建 DefaultFuture（注册到 FUTURES map + 超时定时器）
        DefaultFuture future = new DefaultFuture(channel, req.getId(), timeout);

        try {
            // 发送到 raw channel
            channel.send(req);
        } catch (Exception e) {
            // 发送失败，移除 future
            future.cancel(false);
            DefaultFuture.closeChannel(channel);
            throw e;
        }

        return future;
    }

    // ==================== 委托给 raw channel ====================

    @Override
    public InetSocketAddress getLocalAddress() { return channel.getLocalAddress(); }

    @Override
    public InetSocketAddress getRemoteAddress() { return channel.getRemoteAddress(); }

    @Override
    public boolean isConnected() { return channel.isConnected(); }

    @Override
    public void send(Object message) throws Exception { channel.send(message); }

    @Override
    public void close() { channel.close(); }

    @Override
    public boolean isClosed() { return channel.isClosed(); }

    @Override
    public boolean hasAttribute(String key) { return channel.hasAttribute(key); }

    @Override
    public Object getAttribute(String key) { return channel.getAttribute(key); }

    @Override
    public void setAttribute(String key, Object value) { channel.setAttribute(key, value); }

    @Override
    public void removeAttribute(String key) { channel.removeAttribute(key); }
}
