package com.securelogin;

import com.securelogin.network.LoginProtocol;
import com.securelogin.server.LoginService;
import com.securelogin.server.InviteCommand;
import com.securelogin.transport.SecureTransport;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.fml.common.Mod;

@Mod("securelogin")
public final class SecureLogin {
    public SecureLogin() {
        LoginProtocol.register();
        com.securelogin.network.ApprovalProtocol.register();
        com.securelogin.network.CenterProtocol.register();
        MinecraftForge.EVENT_BUS.addListener(LoginService::serverTick);
        MinecraftForge.EVENT_BUS.addListener(SecureTransport::start);
        MinecraftForge.EVENT_BUS.addListener(LoginService::start);
        MinecraftForge.EVENT_BUS.addListener(InviteCommand::register);
        MinecraftForge.EVENT_BUS.addListener(LoginService::negotiate);
        MinecraftForge.EVENT_BUS.addListener(this::stop);
    }

    private void stop(ServerStoppedEvent event) {
        LoginService.stop();
        SecureTransport.stop();
    }
}
