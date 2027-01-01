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
        channel.registerMessage(3, Request.class, AdminPackets::writeRequest, AdminPackets::readRequest, (r,src) -> {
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

    static void writeRequest(Request r, FriendlyByteBuf b) {
        b.writeUUID(r.nonce()); b.writeEnum(r.action()); b.writeInt(r.index()); b.writeUtf(r.filter(),16);
    }

    static Request readRequest(FriendlyByteBuf b) {
        var r = new Request(b.readUUID(),b.readEnum(Action.class),b.readInt(),b.readUtf(16));
        if (b.isReadable()) throw new IllegalArgumentException("Invalid admin request");
        return r;
    }

    static void write(View v, FriendlyByteBuf b) {
        b.writeUUID(v.nonce()); b.writeUUID(v.replyTo());
        var q = v.query(); var p = v.page();
        b.writeUtf(q.filter(),16); b.writeInt(q.accountsPage()); b.writeUtf(q.account(),16); b.writeInt(q.devicesPage());
        if (!q.directory()) {
            var profile = p.profile();
            b.writeUUID(profile.accountId());
            b.writeUUID(profile.minecraftId());
            b.writeBoolean(profile.onlineMode());
            b.writeUtf(profile.status(),32);
            b.writeVarInt(profile.trusted());
            b.writeBoolean(profile.totp());
        }
        b.writeBoolean(p.more());
        b.writeCollection(p.rows(), (buf,row) -> {
            buf.writeUUID(row.id()); buf.writeUtf(row.name(),32); buf.writeUtf(row.status(),32);
        });
        b.writeUtf(v.notice(),32);
        if (v.report() instanceof Audit audit) {
            b.writeByte(1);
            b.writeUtf(audit.name(),16);
            b.writeCollection(audit.entries(), (buf,e) -> {
                buf.writeLong(e.time());
                buf.writeUtf(e.action(),64);
                buf.writeUtf(e.actor(),80);
                buf.writeUtf(e.target(),64);
            });
        } else if (v.report() instanceof Sessions sessions) {
            b.writeByte(2);
            b.writeVarInt(sessions.pending());
            b.writeVarInt(sessions.reservedOrOnline());
            b.writeVarInt(sessions.online());
            b.writeVarInt(sessions.page());
            b.writeCollection(sessions.players(), (buf,name) -> buf.writeUtf(name,16));
        } else if (v.report() instanceof Handoff handoff) {
            b.writeByte(3);
            b.writeUtf(handoff.name(),16);
            b.writeUtf(handoff.path(),128);
        } else {
            b.writeByte(0);
        }
    }

    static View read(FriendlyByteBuf b) {
        var nonce = b.readUUID(); var replyTo = b.readUUID();
        var q = new Query(b.readUtf(16),b.readInt(),b.readUtf(16),b.readInt());
        Profile profile = q.directory() ? null : new Profile(b.readUUID(),b.readUUID(),b.readBoolean(),
                b.readUtf(32),b.readVarInt(),b.readBoolean());
        boolean more = b.readBoolean();
        int count = readCount(b,AdminPanel.PAGE_SIZE);
        if (q.accountsPage()<0 || q.devicesPage()<0)
            throw new IllegalArgumentException("Invalid admin page");
        var rows = new ArrayList<Row>(count);
        for (int i=0; i<count; i++) rows.add(new Row(b.readUUID(),b.readUtf(32),b.readUtf(32)));
        var page = new Page(profile,List.copyOf(rows),more);
        var view = new View(nonce,replyTo,q,page,b.readUtf(32),readReport(b));
        if (b.isReadable()) throw new IllegalArgumentException("Invalid admin view");
        return view;
    }

    private static int readCount(FriendlyByteBuf b, int limit) {
        int count = b.readVarInt();
        if (count < 0 || count > limit) throw new IllegalArgumentException("Invalid admin row count");
        return count;
    }

    private static Report readReport(FriendlyByteBuf b) {
        return switch (b.readUnsignedByte()) {
            case 0 -> null;
            case 1 -> {
                String name = b.readUtf(16);
                int count = readCount(b,AdminPanel.AUDIT_LIMIT);
                var entries = new ArrayList<Entry>(count);
                for (int i=0; i<count; i++) {
                    entries.add(new Entry(b.readLong(), b.readUtf(64), b.readUtf(80), b.readUtf(64)));
                }
                yield new Audit(name, List.copyOf(entries));
            }
            case 2 -> {
                int pending = b.readVarInt(), reserved = b.readVarInt(), online = b.readVarInt(), page = b.readVarInt();
                int count = readCount(b,AdminPanel.SESSION_PAGE_SIZE);
                if (pending < 0 || reserved < 0 || online < 0 || page < 0
                        || (long)page * AdminPanel.SESSION_PAGE_SIZE + count > online)
                    throw new IllegalArgumentException("Invalid session counts");
                var names = new ArrayList<String>(count);
                for (int i=0; i<count; i++) names.add(b.readUtf(16));
                yield new Sessions(pending, reserved, online, page, List.copyOf(names));
            }
            case 3 -> new Handoff(b.readUtf(16), b.readUtf(128));
            default -> throw new IllegalArgumentException("Unknown admin report");
        };
    }
    private AdminPackets() {}
}
