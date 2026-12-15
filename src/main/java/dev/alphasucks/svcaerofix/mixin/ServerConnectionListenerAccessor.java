package dev.alphasucks.svcaerofix.mixin;

import io.netty.channel.ChannelFuture;
import net.minecraft.server.network.ServerConnectionListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(ServerConnectionListener.class)
public interface ServerConnectionListenerAccessor {
    /** The server's bound channels: the TCP game port, and Sable's UDP channel on the same port. */
    @Accessor("channels")
    List<ChannelFuture> voicechat_aeronautics_fix$getChannels();
}
