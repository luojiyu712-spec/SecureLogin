package com.securelogin.mixin;

import com.securelogin.transport.SecureTransport;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.server.network.ServerHandshakePacketListenerImpl;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerHandshakePacketListenerImpl.class)
abstract class CleartextLoginMixin {
    @Shadow @Final private Connection connection;
    @Inject(method = "handleIntention", at = @At("HEAD"), cancellable = true)
    private void securelogin$requireTls(ClientIntentionPacket packet, CallbackInfo ci) {
        SecureTransport.receivedIntention(connection.channel());
        if (packet.getIntention() == ConnectionProtocol.LOGIN && !SecureTransport.isProtected(connection)) {
            ci.cancel();
            connection.disconnect(Component.literal("SecureLogin requires TLS 1.3"));
        }
    }
}
