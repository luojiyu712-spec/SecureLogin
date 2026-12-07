package com.securelogin.network;

import com.securelogin.client.AdminScreen;
import com.securelogin.network.AdminPanel.*;
import com.securelogin.server.AdminConsole;
import com.securelogin.transport.SecureTransport;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.simple.SimpleChannel;

final class AdminPackets {
    static void register(SimpleChannel channel) {
        channel.registerMessage(3, Request.class, (r,b) -> {
            b.writeUUID(r.nonce()); b.writeEnum(r.action()); b.writeInt(r.index()); b.writeUtf(r.filter(),16);
        }, b -> {
            var r = new Request(b.readUUID(),b.readEnum(Action.class),b.readInt(),b.readUtf(16));
            if (b.isReadable()) throw new IllegalArgumentException("Invalid admin request");
            return r;
        }, (r,src) -> {
            var ctx = src.get();
            var c = ctx.getNetworkManager();
            if (SecureTransport.isProtected(c) && AdminConsole.claim(c,r.nonce()))
                ctx.enqueueWork(() -> { if (ctx.getSender()!=null) AdminConsole.answer(ctx.getSender(),r); });
            ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        channel.registerMessage(4, View.class, AdminPackets::write, AdminPackets::read, (v,src) -> {
            var ctx = src.get();
            var c = ctx.getNetworkManager();
            if (SecureTransport.isProtected(c)) ctx.enqueueWork(() ->
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> AdminScreen.receive(c,v)));
            ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    static void write(View v, FriendlyByteBuf b) {
        b.writeUUID(v.nonce()); b.writeUUID(v.replyTo());
        var q = v.query(); var p = v.page();
        b.writeUtf(q.filter(),16); b.writeInt(q.accountsPage()); b.writeUtf(q.account(),16); b.writeInt(q.devicesPage());
        b.writeUtf(p.status(),32); b.writeInt(p.trusted()); b.writeBoolean(p.totp()); b.writeBoolean(p.more());
        b.writeCollection(p.rows(), (buf,row) -> {
            buf.writeUUID(row.id()); buf.writeUtf(row.name(),32); buf.writeUtf(row.status(),32);
        });
        b.writeUtf(v.notice(),32);
    }

    static View read(FriendlyByteBuf b) {
        var nonce = b.readUUID(); var replyTo = b.readUUID();
        var q = new Query(b.readUtf(16),b.readInt(),b.readUtf(16),b.readInt());
        String status = b.readUtf(32); int trusted = b.readInt();
        boolean totp = b.readBoolean(), more = b.readBoolean();
        int count = b.readVarInt();
        if (count < 0 || count > AdminPanel.PAGE_SIZE || q.accountsPage()<0 || q.devicesPage()<0)
            throw new IllegalArgumentException("Invalid admin page");
        var rows = new ArrayList<Row>(count);
        for (int i=0; i<count; i++) rows.add(new Row(b.readUUID(),b.readUtf(32),b.readUtf(32)));
        var view = new View(nonce,replyTo,q,new Page(status,trusted,totp,List.copyOf(rows),more),b.readUtf(32));
        if (b.isReadable()) throw new IllegalArgumentException("Invalid admin view");
        return view;
    }
    private AdminPackets() {}
}
