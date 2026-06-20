package org.apache.dubbo.remoting;

import java.net.InetSocketAddress;

/**
 * 传输层通道接口 — 对底层网络连接的抽象。
 *
 * 对应 Dubbo 源码：org.apache.dubbo.remoting.Channel
 */
public interface Channel {

    InetSocketAddress getLocalAddress();

    InetSocketAddress getRemoteAddress();

    boolean isConnected();

    void send(Object message) throws Exception;

    void close();

    boolean isClosed();

    boolean hasAttribute(String key);

    Object getAttribute(String key);

    void setAttribute(String key, Object value);

    void removeAttribute(String key);
}
