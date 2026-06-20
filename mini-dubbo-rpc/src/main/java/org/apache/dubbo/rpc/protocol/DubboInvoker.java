package org.apache.dubbo.rpc.protocol;

import org.apache.dubbo.common.URL;
import org.apache.dubbo.remoting.exchange.ExchangeChannel;
import org.apache.dubbo.rpc.AppResponse;
import org.apache.dubbo.rpc.Invocation;
import org.apache.dubbo.rpc.Result;
import org.apache.dubbo.rpc.RpcException;
import org.apache.dubbo.rpc.RpcInvocation;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Dubbo 协议 Invoker — Consumer 端真正发送 RPC 请求的 Invoker。
 *
 * 通过 ExchangeChannel 发送请求：
 *   1. 设置 PATH_KEY、VERSION_KEY 到 attachments
 *   2. 调用 exchangeChannel.request(data, timeout) → CompletableFuture
 *   3. future.get(timeout) 阻塞等待响应（超时由 HashedWheelTimer 检测）
 *
 * 对应 Dubbo 源码：org.apache.dubbo.rpc.protocol.dubbo.DubboInvoker
 */
public class DubboInvoker<T> extends AbstractInvoker<T> {

    private final ExchangeChannel exchangeChannel;

    public DubboInvoker(Class<T> type, URL url, ExchangeChannel exchangeChannel) {
        super(type, url);
        this.exchangeChannel = exchangeChannel;
    }

    @Override
    protected Result doInvoke(Invocation invocation) throws RpcException {
        RpcInvocation rpcInvocation = (RpcInvocation) invocation;

        // 设置服务路径和版本到 attachments
        rpcInvocation.setAttachment("path", getUrl().getServiceInterface());
        rpcInvocation.setAttachment("version", getUrl().getParameter("version", ""));

        // 获取超时时间
        int timeout = getUrl().getMethodParameter(invocation.getMethodName(), "timeout", 3000);

        try {
            // 通过 ExchangeChannel 发送请求，返回 CompletableFuture
            // DefaultFuture 内部会注册 HashedWheelTimer 超时任务
            CompletableFuture<Object> future = exchangeChannel.request(rpcInvocation, timeout);

            // 阻塞等待结果（超时由 DefaultFuture 的定时器处理，会 completeExceptionally）
            Object result = future.get(timeout, TimeUnit.MILLISECONDS);

            if (result == null) {
                throw new RpcException("Response result is null");
            }
            if (!(result instanceof AppResponse)) {
                throw new RpcException("Unexpected result type: " + result.getClass().getName());
            }
            return (AppResponse) result;

        } catch (RpcException e) {
            throw e;
        } catch (Exception e) {
            throw new RpcException("Failed to invoke " + getUrl().getServiceInterface() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void destroy() {
        super.destroy();
        exchangeChannel.close();
    }
}
