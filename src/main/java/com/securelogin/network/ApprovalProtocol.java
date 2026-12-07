package com.securelogin.network;

import com.securelogin.client.ApprovalScreen;
import com.securelogin.server.LoginService;
import com.securelogin.transport.SecureTransport;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.*;
import net.minecraftforge.network.simple.SimpleChannel;

public final class ApprovalProtocol {
    public record Notice(UUID id, boolean replacement, String account, String deviceName, String fingerprint, String pairing, long created, long expires) {}
    public record Answer(UUID id, Choice choice) {}
    public record Closed(UUID id) {}
    private static final io.netty.util.AttributeKey<Notice> OFFER = io.netty.util.AttributeKey.valueOf("securelogin.online-offer");
    public enum Choice { DENY, ALLOW, BLOCK }
    private static final SimpleChannel CHANNEL = NetworkRegistry.ChannelBuilder
            .named(ResourceLocation.fromNamespaceAndPath("securelogin", "approvals")).networkProtocolVersion(() -> "5")
            .clientAcceptedVersions(v -> "5".equals(v) || NetworkRegistry.ABSENT.version().equals(v) || NetworkRegistry.ACCEPTVANILLA.equals(v))
            .serverAcceptedVersions("5"::equals).simpleChannel();

    public static void register() {
        CHANNEL.registerMessage(0, Notice.class, (n,b) -> {
            b.writeUUID(n.id); b.writeBoolean(n.replacement); b.writeUtf(n.account,16); b.writeUtf(n.deviceName,32); b.writeUtf(n.fingerprint,64);
            b.writeUtf(n.pairing,6); b.writeLong(n.created); b.writeLong(n.expires);
        }, b -> new Notice(b.readUUID(),b.readBoolean(),b.readUtf(16),b.readUtf(32),b.readUtf(64),b.readUtf(6),b.readLong(),b.readLong()),
            (n,source) -> {
                var ctx = source.get();
                ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ApprovalScreen.open(ctx.getNetworkManager(), n)));
                ctx.setPacketHandled(true);
            }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(1, Answer.class, (a,b) -> { b.writeUUID(a.id); b.writeEnum(a.choice); },
            b -> new Answer(b.readUUID(), b.readEnum(Choice.class)), (answer,source) -> {
                var ctx = source.get();
                // Drop unrelated and repeated decisions before scheduling any main-thread work.
                var attr = ctx.getNetworkManager().channel().attr(OFFER);
                Notice offered = attr.get();
                if (offered == null || !offered.id().equals(answer.id()) || !attr.compareAndSet(offered,null)) {
                    ctx.setPacketHandled(true);
                    return;
                }
                ctx.enqueueWork(() -> {
                    var player = ctx.getSender();
                    if (player != null && SecureTransport.isProtected(ctx.getNetworkManager()))
                        feedback(player, answer.choice(), LoginService.decide(player, answer));
                });
                ctx.setPacketHandled(true);
            }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(2, Closed.class, (c,b) -> b.writeUUID(c.id), b -> new Closed(b.readUUID()), (c,source) -> {
            var ctx = source.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ApprovalScreen.close(ctx.getNetworkManager(), c.id)));
            ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }
    private static MutableComponent link(Notice n, String action, ChatFormatting color) {
        String label = n.replacement() && action.equals("allow") ? "replace" : action;
        return Component.translatable("securelogin.chat_" + label).withStyle(style -> style.withColor(color)
                .withUnderlined(true).withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                        "/securelogin approval " + action + " " + n.id())));
    }

    public static void notify(ServerPlayer player, Notice notice) {
        player.connection.connection.channel().attr(OFFER).set(notice);
        var message = Component.translatable(notice.replacement() ? "securelogin.chat_replace_request" : "securelogin.chat_request",
                notice.account(), notice.pairing()).append("\n")
                .append(link(notice,"allow",ChatFormatting.GREEN)).append("  ")
                .append(link(notice,"deny",ChatFormatting.YELLOW)).append("  ");
        if (!notice.replacement()) message.append(link(notice,"block",ChatFormatting.RED)).append("  ");
        player.sendSystemMessage(message.append(link(notice,"details",ChatFormatting.AQUA)));
    }

    public static void notify(ServerPlayer player, Closed closed) {
        var attr = player.connection.connection.channel().attr(OFFER);
        Notice offer = attr.get();
        if (offer != null && offer.id().equals(closed.id())) attr.compareAndSet(offer,null);
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), closed);
    }

    public static int chatAction(ServerPlayer player, UUID id, String action) {
        var connection = player.connection.connection;
        var attr = connection.channel().attr(OFFER);
        var offer = attr.get();
        if (offer == null || !offer.id().equals(id) || !SecureTransport.isProtected(connection)
                || !LoginService.pending(player,id)) {
            player.sendSystemMessage(Component.translatable("securelogin.chat_expired"));
            return 0;
        }
        if (action.equals("details")) {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),offer);
            return 1;
        }
        Choice choice = Choice.valueOf(action.toUpperCase(java.util.Locale.ROOT));
        boolean accepted = !(offer.replacement() && choice == Choice.BLOCK) && attr.compareAndSet(offer,null)
                && LoginService.decide(player,new Answer(id,choice));
        feedback(player,choice,accepted);
        return accepted ? 1 : 0;
    }

    private static void feedback(ServerPlayer player, Choice choice, boolean accepted) {
        String key = accepted ? "securelogin.chat_sent_" + choice.name().toLowerCase(java.util.Locale.ROOT)
                : "securelogin.chat_expired";
        player.sendSystemMessage(Component.translatable(key));
    }

    public static void answer(UUID id, Choice choice) { CHANNEL.sendToServer(new Answer(id,choice)); }
    private ApprovalProtocol() {}
}
