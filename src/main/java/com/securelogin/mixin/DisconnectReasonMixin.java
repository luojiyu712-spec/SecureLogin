package com.securelogin.mixin;

import com.securelogin.server.LoginService;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(ServerGamePacketListenerImpl.class)
abstract class DisconnectReasonMixin {
    @Shadow @Final public Connection connection;

    // Cosmetic only. Keep vanilla's disconnect if another mod replaces this method.
    @ModifyVariable(method = "disconnect(Lnet/minecraft/network/chat/Component;)V",
            at = @At("HEAD"), argsOnly = true, require = 0)
    private Component securelogin$takeoverReason(Component reason) {
        return LoginService.disconnectReason(connection, reason);
    }
}
