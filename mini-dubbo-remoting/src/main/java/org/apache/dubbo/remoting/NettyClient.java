package org.apache.dubbo.remoting;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Netty 客户端 — 连接 Provider，发送 RPC 请求。
 *
 * 对应 Dubbo 源码：org.apache.dubbo.remoting.transport.netty4.NettyClient
 */
public class NettyClient {

    private static final Logger logger = LoggerFactory.getLogger(NettyClient.class);

    private final String host;
    private final int port;
    private volatile io.netty.channel.Channel rawChannel;
    private EventLoopGroup group;

    public NettyClient(String host, int port) {
        this.host = host;
        this.port = port;
    }

    public void connect() throws InterruptedException {
        group = new NioEventLoopGroup();
        Bootstrap bootstrap = new Bootstrap();
        bootstrap.group(group)
                .channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline()
                                .addLast("frameDecoder", new DubboFrameDecoder())
                                .addLast("encoder", new RequestEncoder())
                                .addLast("decoder", new ResponseDecoder())
                                .addLast("handler", new ClientHandler());
                    }
                });

        ChannelFuture future = bootstrap.connect(host, port).sync();
        this.rawChannel = future.channel();
        logger.info("Netty Client connected to " + host + ":" + port);
    }

    /**
     * 获取包装后的 Channel（供 HeaderExchangeChannel 使用）
     */
    public NettyChannel getChannel() {
        return NettyChannel.getOrAdd(rawChannel);
    }

    public void close() {
        if (rawChannel != null) {
            NettyChannel nettyChannel = NettyChannel.getOrAdd(rawChannel);
            if (nettyChannel != null) {
                DefaultFuture.closeChannel(nettyChannel);
                NettyChannel.remove(rawChannel);
            }
            rawChannel.close();
        }
        if (group != null) group.shutdownGracefully();
        logger.info("Netty Client closed");
    }

    // ==================== 编解码器 ====================

    private static class RequestEncoder extends ChannelOutboundHandlerAdapter {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            if (msg instanceof Request) {
                ByteBuf out = ctx.alloc().buffer();
                DubboCodec.encodeRequest(out, (Request) msg);
                ctx.write(out, promise);
            } else {
                ctx.write(msg, promise);
            }
        }
    }

    private static class ResponseDecoder extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (!(msg instanceof ByteBuf)) {
                ctx.fireChannelRead(msg);
                return;
            }

            ByteBuf buf = (ByteBuf) msg;
            try {
                DubboCodec.Header header = DubboCodec.decodeHeader(buf);
                if (header == null) return;

                if (!header.isResponse()) {
                    throw new RuntimeException("Expected response but got type: " + header.getType());
                }

                if (buf.readableBytes() < header.getDataLength()) {
                    throw new RuntimeException("Incomplete data: expected " + header.getDataLength()
                            + " but got " + buf.readableBytes());
                }

                Object data = DubboCodec.decodeData(buf, header.getDataLength());

                Response response = new Response(header.getId());
                if (data instanceof String) {
                    response.setErrorMsg((String) data);
                } else {
                    response.setResult(data);
                }

                ctx.fireChannelRead(response);
            } finally {
                buf.release();
            }
        }
    }

    /**
     * 业务处理器 — 响应到达时，通过 DefaultFuture.received() 匹配 ID
     */
    private static class ClientHandler extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (msg instanceof Response) {
                Response response = (Response) msg;
                // 通过 NettyChannel 查找包装器，然后交给 DefaultFuture 匹配
                NettyChannel channel = NettyChannel.getOrAdd(ctx.channel());
                DefaultFuture.received(channel, response);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            // 连接断开时，fail 所有该 channel 上的 pending future
            NettyChannel channel = NettyChannel.getOrAdd(ctx.channel());
            if (channel != null) {
                DefaultFuture.closeChannel(channel);
                NettyChannel.remove(ctx.channel());
            }
            logger.warn("Channel disconnected: " + ctx.channel().remoteAddress());
            super.channelInactive(ctx);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            logger.error("Client handler error", cause);
            ctx.close();
        }
    }
}
