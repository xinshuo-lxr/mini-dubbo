package org.apache.dubbo.remoting;

import io.netty.buffer.ByteBuf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Netty Channel 包装器 — 把 io.netty.channel.Channel 适配为 dubbo Channel 接口。
 *
 * 对应 Dubbo 源码：org.apache.dubbo.remoting.transport.netty4.NettyChannel
 */
public class NettyChannel implements Channel {

    private static final Logger logger = LoggerFactory.getLogger(NettyChannel.class);

    /** 缓存：Netty Channel → NettyChannel（避免重复创建） */
    private static final ConcurrentMap<io.netty.channel.Channel, NettyChannel> CHANNEL_MAP = new ConcurrentHashMap<>();

    private final io.netty.channel.Channel channel;
    private final ConcurrentMap<String, Object> attributes = new ConcurrentHashMap<>();

    private NettyChannel(io.netty.channel.Channel channel) {
        this.channel = channel;
    }

    /**
     * 获取或创建 NettyChannel（带缓存）
     */
    public static NettyChannel getOrAdd(io.netty.channel.Channel ch) {
        if (ch == null) return null;
        NettyChannel nettyChannel = CHANNEL_MAP.get(ch);
        if (nettyChannel == null) {
            NettyChannel nc = new NettyChannel(ch);
            if (ch.isActive()) {
                nettyChannel = CHANNEL_MAP.putIfAbsent(ch, nc);
                if (nettyChannel == null) {
                    nettyChannel = nc;
                }
            }
        }
        return nettyChannel;
    }

    /**
     * 移除缓存
     */
    public static void remove(io.netty.channel.Channel ch) {
        if (ch == null) return;
        CHANNEL_MAP.remove(ch);
    }

    public io.netty.channel.Channel getNettyChannel() {
        return channel;
    }

    @Override
    public InetSocketAddress getLocalAddress() {
        return (InetSocketAddress) channel.localAddress();
    }

    @Override
    public InetSocketAddress getRemoteAddress() {
        return (InetSocketAddress) channel.remoteAddress();
    }

    @Override
    public boolean isConnected() {
        return !isClosed() && channel.isActive();
    }

    @Override
    public void send(Object message) throws Exception {
        if (isClosed()) {
            throw new RuntimeException("Channel is closed: " + channel.remoteAddress());
        }
        channel.writeAndFlush(message);
    }

    @Override
    public void close() {
        try {
            remove(channel);
            channel.close();
        } catch (Exception e) {
            logger.warn("Failed to close channel: " + e.getMessage());
        }
    }

    @Override
    public boolean isClosed() {
        return !channel.isActive();
    }

    @Override
    public boolean hasAttribute(String key) {
        return attributes.containsKey(key);
    }

    @Override
    public Object getAttribute(String key) {
        return attributes.get(key);
    }

    @Override
    public void setAttribute(String key, Object value) {
        attributes.put(key, value);
    }

    @Override
    public void removeAttribute(String key) {
        attributes.remove(key);
    }

    @Override
    public int hashCode() {
        return channel.hashCode();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof NettyChannel)) return false;
        return channel.equals(((NettyChannel) obj).channel);
    }

    @Override
    public String toString() {
        return "NettyChannel [channel=" + channel + "]";
    }
}
