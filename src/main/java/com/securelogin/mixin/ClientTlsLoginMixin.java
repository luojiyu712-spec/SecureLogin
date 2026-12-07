package com.securelogin.mixin;

import com.securelogin.transport.ClientTls;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import java.net.InetSocketAddress;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Connection.class)
abstract class ClientTlsLoginMixin {
    @Unique private volatile Channel securelogin$tcpChannel;

    // The TCP connect future can wake the connector before channelActive publishes Connection.channel.
    @Inject(method = "connect(Ljava/net/InetSocketAddress;ZLnet/minecraft/network/Connection;)Lio/netty/channel/ChannelFuture;", at = @At("RETURN"))
    private static void securelogin$rememberTcpChannel(InetSocketAddress remote, boolean epoll, Connection connection,
                                                       CallbackInfoReturnable<ChannelFuture> ci) {
        ((ClientTlsLoginMixin)(Object)connection).securelogin$tcpChannel = ci.getReturnValue().channel();
    }

    @Inject(method = "setListener", at = @At("RETURN"))
    private void securelogin$startTls(PacketListener listener, CallbackInfo ci) {
        if (listener instanceof ClientLoginDataAccessor login)
            ClientTls.beforeLogin((Connection)(Object)this, login.securelogin$target(), securelogin$tcpChannel);
    }
}
