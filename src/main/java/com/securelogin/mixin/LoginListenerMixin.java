package com.securelogin.mixin;

import com.mojang.authlib.GameProfile;
import com.securelogin.server.LoginService;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLoginPacketListenerImpl.class)
abstract class LoginListenerMixin {
    @Shadow @Final private Connection connection;
    @Shadow @Final private MinecraftServer server;
    @Shadow public GameProfile gameProfile;
    @Shadow private int tick;
    @Shadow public abstract void disconnect(Component reason);

    @Inject(method = "<init>", at = @At("RETURN"))
    private void securelogin$started(MinecraftServer server, Connection connection, CallbackInfo ci) {
        if (!connection.isMemoryConnection()) LoginService.started(connection);
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void securelogin$poll(CallbackInfo ci) {
        // Exclude only interactive waiting ticks. Vanilla increments the counter at tick end.
        if (!connection.isMemoryConnection() && tick < 600 && LoginService.tick(connection)) tick--;
    }

    // Other login hooks can cancel at HEAD and retry next tick. Reserve only once
    // vanilla has reached its admission checks, before any login-success or duplicate-player effects.
    @Inject(method = "handleAcceptedLogin()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/players/PlayerList;canPlayerLogin(Ljava/net/SocketAddress;Lcom/mojang/authlib/GameProfile;)Lnet/minecraft/network/chat/Component;"),
            cancellable = true)
    private void securelogin$admit(CallbackInfo ci) {
        if (connection.isMemoryConnection()) return;
        Component refusal = LoginService.admissionFailure(server, connection, gameProfile);
        if (refusal != null) {
            ci.cancel();
            disconnect(refusal);
        }
    }

    @Inject(method = "handleAcceptedLogin()V", at = @At(value = "INVOKE_ASSIGN",
            target = "Lnet/minecraft/server/players/PlayerList;getPlayerForLogin(Lcom/mojang/authlib/GameProfile;)Lnet/minecraft/server/level/ServerPlayer;"))
    private void securelogin$finishTakeover(CallbackInfo ci) {
        if (!connection.isMemoryConnection()) LoginService.finishTakeover(connection);
    }

    @Inject(method = "placeNewPlayer", at = @At("HEAD"), cancellable = true)
    private void securelogin$checkPlacement(ServerPlayer player, CallbackInfo ci) {
        if (!connection.isMemoryConnection() && !LoginService.reservedFor(connection, player.getGameProfile())) {
            ci.cancel();
            connection.disconnect(Component.translatable("securelogin.denied"));
        }
    }

    @Inject(method = "placeNewPlayer", at = @At("RETURN"))
    private void securelogin$placed(ServerPlayer player, CallbackInfo ci) {
        if (!connection.isMemoryConnection()) LoginService.placed(connection);
    }
}
