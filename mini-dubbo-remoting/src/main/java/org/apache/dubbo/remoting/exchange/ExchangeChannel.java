package org.apache.dubbo.remoting.exchange;

import org.apache.dubbo.remoting.Channel;

import java.util.concurrent.CompletableFuture;

/**
 * 交换层通道 — 在 Channel 之上提供 Request/Response 语义。
 *
 * 核心方法：request() 发送请求并返回 CompletableFuture，
 * 响应到达时通过 ID 匹配自动 complete。
 *
 * 对应 Dubbo 源码：org.apache.dubbo.remoting.exchange.ExchangeChannel
 */
public interface ExchangeChannel extends Channel {

    /**
     * 发送请求，返回 CompletableFuture（默认超时 3000ms）
     */
    CompletableFuture<Object> request(Object request) throws Exception;

    /**
     * 发送请求，指定超时时间
     */
    CompletableFuture<Object> request(Object request, int timeout) throws Exception;
}
