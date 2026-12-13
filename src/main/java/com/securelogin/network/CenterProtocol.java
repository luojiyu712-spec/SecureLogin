package com.securelogin.network;

import com.securelogin.client.SecurityScreen;
import com.securelogin.server.SecurityCenter;
import com.securelogin.transport.SecureTransport;
import java.util.Optional;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.*;
import net.minecraftforge.network.simple.SimpleChannel;

public final class CenterProtocol {
    private record Open() {}
    private static final String VERSION = "7";
    private static final SimpleChannel CHANNEL = NetworkRegistry.ChannelBuilder
            .named(ResourceLocation.fromNamespaceAndPath("securelogin", "center")).networkProtocolVersion(() -> VERSION)
            .clientAcceptedVersions(v -> VERSION.equals(v) || NetworkRegistry.ABSENT.version().equals(v) || NetworkRegistry.ACCEPTVANILLA.equals(v))
            .serverAcceptedVersions(VERSION::equals).simpleChannel();

    public static void register() {
        AdminPackets.register(CHANNEL);
        CHANNEL.registerMessage(0, Center.Request.class, (r,b) -> {
            b.writeUUID(r.nonce()); b.writeEnum(r.action()); b.writeInt(r.page()); b.writeUUID(r.target());
            b.writeUtf(r.password(),256); b.writeUtf(r.value(),256);
        }, b -> {
            var r = new Center.Request(b.readUUID(),b.readEnum(Center.Action.class),b.readInt(),b.readUUID(),b.readUtf(256),b.readUtf(256));
            if (b.isReadable()) throw new IllegalArgumentException("Invalid security request");
            return r;
        }, (r,src) -> {
            var ctx = src.get();
            var conn = ctx.getNetworkManager();
            if (SecureTransport.isProtected(conn) && SecurityCenter.claim(conn,r.nonce()))
                ctx.enqueueWork(() -> { if (ctx.getSender()!=null) SecurityCenter.answer(ctx.getSender(),r); });
            ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(1, Center.View.class, (v,b) -> {
            b.writeUUID(v.nonce()); b.writeEnum(v.action()); b.writeUtf(v.account(),16); b.writeUUID(v.device());
            b.writeBoolean(v.enabled()); b.writeInt(v.page()); b.writeBoolean(v.more());
            b.writeCollection(v.rows(),(buf,s) -> buf.writeUtf(s,150)); b.writeUtf(v.notice(),32);
        }, b -> {
            var nonce=b.readUUID(); var action=b.readEnum(Center.Action.class); String account=b.readUtf(16);
            var device=b.readUUID(); boolean enabled=b.readBoolean(); int page=b.readInt(); boolean more=b.readBoolean();
            int count=b.readVarInt();
            if (count<0 || count>10) throw new IllegalArgumentException("Invalid security view");
            var rows=new java.util.ArrayList<String>(count);
            for(int i=0;i<count;i++) rows.add(b.readUtf(150));
            var v=new Center.View(nonce,action,account,device,enabled,page,more,java.util.List.copyOf(rows),b.readUtf(32));
            if (b.isReadable()) throw new IllegalArgumentException("Invalid security view");
            return v;
        }, (v,src) -> {
            var ctx=src.get(); var conn=ctx.getNetworkManager();
            if (SecureTransport.isProtected(conn)) ctx.enqueueWork(() ->
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> SecurityScreen.open(conn,v)));
            ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(2,Open.class,(msg,b) -> {},b -> {
            if (b.isReadable()) throw new IllegalArgumentException("Invalid security center open request");
            return new Open();
        },(msg,src) -> {
            var ctx=src.get();
            var connection=ctx.getNetworkManager();
            if (SecureTransport.isProtected(connection) && SecurityCenter.claimOpen(connection))
                ctx.enqueueWork(() -> { if(ctx.getSender()!=null) SecurityCenter.openClaimed(ctx.getSender(),Center.Action.HOME); });
            ctx.setPacketHandled(true);
        },Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }
    public static void open(Connection connection) {
        if (SecureTransport.isProtected(connection) && CHANNEL.isRemotePresent(connection))
            CHANNEL.sendTo(new Open(),connection,NetworkDirection.PLAY_TO_SERVER);
    }
    public static void send(ServerPlayer p, Center.View v) { CHANNEL.send(PacketDistributor.PLAYER.with(() -> p),v); }
    public static void adminView(ServerPlayer p, AdminPanel.View v) { CHANNEL.send(PacketDistributor.PLAYER.with(() -> p),v); }
    public static void adminRequest(Connection c, AdminPanel.Request r) {
        if (SecureTransport.isProtected(c) && c.isConnected()) CHANNEL.sendTo(r,c,NetworkDirection.PLAY_TO_SERVER);
    }
    public static void request(Connection connection, Center.Request r) {
        if (SecureTransport.isProtected(connection) && connection.isConnected()) CHANNEL.sendTo(r,connection,NetworkDirection.PLAY_TO_SERVER);
    }
    private CenterProtocol() {}
}
