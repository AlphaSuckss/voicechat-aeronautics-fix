package dev.alphasucks.svcaerofix;

import com.mojang.logging.LogUtils;
import de.maxhenkel.voicechat.api.RawUdpPacket;
import de.maxhenkel.voicechat.api.VoicechatSocket;
import dev.alphasucks.svcaerofix.mixin.ServerConnectionListenerAccessor;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.DatagramPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConnectionListener;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.nio.channels.AsynchronousCloseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A voice chat socket that can share the Minecraft server's UDP port with Sable.
 * <p>
 * Sable binds a UDP channel on the Minecraft server's port. When voice chat is set to use that port too
 * ({@code port=-1}, which hosts that give you one port need), its own socket cannot bind and voice chat stops the
 * whole server. If such a channel is bound on the port voice chat asks for, this socket rides on it: datagrams that
 * start with voice chat's magic byte go to voice chat, everything else goes on to Sable as before (Sable's start with
 * a packet id from 0 to 5). On any other port, or without Sable, it is a plain UDP socket like voice chat's own.
 */
public final class SharedPortSocket implements VoicechatSocket {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** Every voice chat packet starts with this byte. */
    private static final byte VOICECHAT_MAGIC_BYTE = (byte) 0xFF;
    private static final String HANDLER_NAME = VoicechatAeronauticsFix.MOD_ID + ":voicechat";
    /** Same as voice chat's own socket: no voice chat packet is bigger. */
    private static final int MAX_PACKET_SIZE = 4096;
    /** About 4 seconds of audio for 20 talking players; past that, packets are late enough to be useless. */
    private static final int QUEUE_SIZE = 4096;
    private static final long DROP_WARNING_INTERVAL_MS = 60_000;

    private final BlockingQueue<RawUdpPacket> received = new ArrayBlockingQueue<>(QUEUE_SIZE);
    private final AtomicLong droppedPackets = new AtomicLong();
    private volatile long lastDropWarning;
    @Nullable
    private volatile Channel sharedChannel;
    @Nullable
    private volatile VoicePacketHandler handler;
    @Nullable
    private volatile DatagramSocket ownSocket;
    /** Only voice chat's server thread reads, so one buffer is enough. */
    private final byte[] readBuffer = new byte[MAX_PACKET_SIZE];
    private volatile boolean closed = true;

    @Override
    public void open(final int port, final String bindAddress) throws Exception {
        if (!this.closed) {
            throw new IllegalStateException("Socket already opened");
        }
        final Channel channel = findDatagramChannel(port);
        if (channel != null) {
            final VoicePacketHandler newHandler = new VoicePacketHandler();
            // Pipeline changes run on the channel's own thread, in order, after any removal a previous socket queued.
            channel.eventLoop().submit(() -> addHandler(channel.pipeline(), newHandler)).get(10, TimeUnit.SECONDS);
            this.sharedChannel = channel;
            this.handler = newHandler;
            this.closed = false;
            LOGGER.info("Voice chat shares UDP port {} with Sable", port);
            return;
        }
        this.ownSocket = bind(port, bindAddress);
        this.closed = false;
    }

    private static void addHandler(final ChannelPipeline pipeline, final VoicePacketHandler handler) {
        // A handler left over from an earlier voice chat server on this channel would take its packets.
        final List<ChannelHandler> stale = new ArrayList<>();
        for (final Map.Entry<String, ChannelHandler> entry : pipeline) {
            if (entry.getValue() instanceof VoicePacketHandler) {
                stale.add(entry.getValue());
            }
        }
        stale.forEach(pipeline::remove);
        pipeline.addFirst(HANDLER_NAME, handler);
    }

    /**
     * Finds a UDP channel the Minecraft server already bound on this port (Sable's). Null when there is none.
     */
    @Nullable
    private static Channel findDatagramChannel(final int port) {
        if (port <= 0) {
            return null;
        }
        final MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        final ServerConnectionListener connection = server == null ? null : server.getConnection();
        if (connection == null) {
            return null;
        }
        final List<ChannelFuture> channels = ((ServerConnectionListenerAccessor) connection).voicechat_aeronautics_fix$getChannels();
        synchronized (channels) {
            for (final ChannelFuture future : channels) {
                final Channel channel = future.channel();
                if (channel instanceof DatagramChannel && channel.isActive()
                        && channel.localAddress() instanceof final InetSocketAddress address && address.getPort() == port) {
                    return channel;
                }
            }
        }
        return null;
    }

    private static DatagramSocket bind(final int port, final String bindAddress) throws Exception {
        InetAddress address = null;
        if (!bindAddress.isEmpty()) {
            try {
                address = InetAddress.getByName(bindAddress);
            } catch (final Exception e) {
                LOGGER.error("Failed to parse voice chat bind address '{}', binding to all addresses", bindAddress, e);
            }
        }
        try {
            return new DatagramSocket(port, address);
        } catch (final BindException e) {
            if (address == null) {
                throw e;
            }
            LOGGER.error("Failed to bind voice chat to address '{}', binding to all addresses", bindAddress);
            return new DatagramSocket(port);
        }
    }

    @Override
    public RawUdpPacket read() throws Exception {
        final DatagramSocket socket = this.ownSocket;
        if (socket != null) {
            final java.net.DatagramPacket packet = new java.net.DatagramPacket(this.readBuffer, this.readBuffer.length);
            socket.receive(packet);
            final long timestamp = System.currentTimeMillis();
            return new Packet(Arrays.copyOf(packet.getData(), packet.getLength()), timestamp, packet.getSocketAddress());
        }
        // Voice chat calls this in a loop until the socket is closed: wait for the next packet, waking up now and
        // then so a close is noticed.
        while (!this.isClosed()) {
            final RawUdpPacket packet = this.received.poll(250, TimeUnit.MILLISECONDS);
            if (packet != null) {
                return packet;
            }
        }
        // Voice chat stays quiet about this exception: it means the socket was closed.
        throw new SocketException("Socket closed", new AsynchronousCloseException());
    }

    @Override
    public void send(final byte[] data, final SocketAddress address) throws Exception {
        if (this.closed) {
            return;
        }
        final DatagramSocket socket = this.ownSocket;
        if (socket != null) {
            socket.send(new java.net.DatagramPacket(data, data.length, address));
            return;
        }
        final VoicePacketHandler current = this.handler;
        final ChannelHandlerContext context = current == null ? null : current.context;
        if (context != null && address instanceof final InetSocketAddress recipient) {
            // Written from this handler's place at the head of the pipeline, so Sable's encoders never see it.
            context.writeAndFlush(new DatagramPacket(Unpooled.wrappedBuffer(data), recipient), context.voidPromise());
        }
    }

    @Override
    public int getLocalPort() {
        final DatagramSocket socket = this.ownSocket;
        if (socket != null) {
            return socket.getLocalPort();
        }
        final Channel channel = this.sharedChannel;
        return channel != null && channel.localAddress() instanceof final InetSocketAddress address ? address.getPort() : -1;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        final DatagramSocket socket = this.ownSocket;
        if (socket != null) {
            try {
                socket.close();
            } catch (final Throwable ignored) {
                // Some JDKs throw an Error when closing a datagram socket.
            }
        }
        // Only take this mod's handler out; the channel is Sable's and stays open.
        final Channel channel = this.sharedChannel;
        final VoicePacketHandler current = this.handler;
        if (channel != null && current != null && channel.isOpen()) {
            channel.eventLoop().execute(() -> {
                if (channel.pipeline().context(current) != null) {
                    channel.pipeline().remove(current);
                }
            });
        }
        this.received.clear();
    }

    @Override
    public boolean isClosed() {
        if (this.closed) {
            return true;
        }
        // Sable's channel closes when the server stops.
        final Channel channel = this.sharedChannel;
        return channel != null && !channel.isOpen();
    }

    private void onDropped() {
        final long dropped = this.droppedPackets.incrementAndGet();
        final long now = System.currentTimeMillis();
        if (now - this.lastDropWarning >= DROP_WARNING_INTERVAL_MS) {
            this.lastDropWarning = now;
            LOGGER.warn("Voice chat is falling behind: {} voice packets dropped so far", dropped);
        }
    }

    private final class VoicePacketHandler extends ChannelInboundHandlerAdapter {
        @Nullable
        private volatile ChannelHandlerContext context;

        @Override
        public void handlerAdded(final ChannelHandlerContext context) {
            this.context = context;
        }

        @Override
        public void handlerRemoved(final ChannelHandlerContext context) {
            this.context = null;
        }

        @Override
        public void channelRead(final ChannelHandlerContext context, final Object message) {
            if (message instanceof final DatagramPacket datagram) {
                final ByteBuf content = datagram.content();
                if (content.isReadable() && content.getByte(content.readerIndex()) == VOICECHAT_MAGIC_BYTE) {
                    try {
                        if (content.readableBytes() <= MAX_PACKET_SIZE && !SharedPortSocket.this.closed) {
                            final RawUdpPacket packet = new Packet(ByteBufUtil.getBytes(content), System.currentTimeMillis(), datagram.sender());
                            // Live audio: when voice chat falls far behind, drop packets instead of piling them up.
                            if (!SharedPortSocket.this.received.offer(packet)) {
                                SharedPortSocket.this.onDropped();
                            }
                        }
                    } finally {
                        datagram.release();
                    }
                    return;
                }
            }
            context.fireChannelRead(message);
        }
    }

    private record Packet(byte[] data, long timestamp, SocketAddress address) implements RawUdpPacket {
        @Override
        public byte[] getData() {
            return this.data;
        }

        @Override
        public long getTimestamp() {
            return this.timestamp;
        }

        @Override
        public SocketAddress getSocketAddress() {
            return this.address;
        }
    }
}
