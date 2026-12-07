package com.securelogin.mixin;

import com.securelogin.transport.SecureTransport;
import io.netty.channel.ChannelPipeline;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
abstract class ServerTlsPipelineMixin {
    @Inject(method = "configureSerialization", at = @At("HEAD"))
    private static void securelogin$tls(ChannelPipeline pipeline, PacketFlow receiving, CallbackInfo ci) {
        if (receiving == PacketFlow.SERVERBOUND) SecureTransport.configureServer(pipeline);
    }
}
