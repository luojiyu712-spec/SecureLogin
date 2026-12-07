package com.securelogin.transport;

import com.securelogin.client.ClientPinPrompt;
import io.netty.channel.Channel;
import io.netty.handler.ssl.SslHandler;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

public final class ClientTls {
    private static final Executor TASKS = SecureTransport.workers("SecureLogin certificate check", 2);

    public static void beforeLogin(Connection connection, ServerData target, Channel tcpChannel) {
        if (connection.isMemoryConnection()) return;
        Channel channel = tcpChannel != null ? tcpChannel : connection.channel();
        try {
            var mc = Minecraft.getInstance();
            if (channel == null || mc.isSameThread() || channel.eventLoop().inEventLoop())
                throw new IllegalStateException("Expected an active TCP connector");
            // Netty completes the connect promise and fires channelActive in the same event-loop task.
            // This barrier runs after that task and establishes visibility before vanilla can send LOGIN.
            boolean active = channel.eventLoop().submit(() -> channel.isActive() && connection.channel() == channel)
                    .get(5, TimeUnit.SECONDS);
            if (!active) throw new IllegalStateException("Login connection closed during channel activation");
            if (target == null) throw new IllegalStateException("Missing selected server address");
            ServerAddress address = ServerAddress.parseString(target.ip);
            String host = address.getHost().toLowerCase(Locale.ROOT);
            if (host.isBlank()) throw new IllegalArgumentException("Invalid server address");
            if (host.contains(":") && !host.startsWith("[")) host = "[" + host + "]";
            String endpoint = host + ":" + address.getPort();
            Path home = mc.gameDirectory.toPath().resolve("securelogin");
            var store = new PinStore(home, endpoint);
            String original = store.read();
            if (original == null && store.explicitlyPlain()) return;
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(28);
            BooleanSupplier live = () -> channel.isActive() && System.nanoTime() - end < 0;
            var trust = new PinnedTrust(original, presented -> {
                if (channel.eventLoop().inEventLoop() || !live.getAsBoolean()) return false;
                return ClientPinPrompt.confirm(connection, endpoint, original, presented, live)
                        .get(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS);
            });
            // Per-connection SSLContext prevents session resumption from skipping a new pin check.
            SSLContext context = SSLContext.getInstance("TLSv1.3");
            context.init(null, new TrustManager[]{trust}, null);
            SslHandler ssl = SecureTransport.handler(context, true, TASKS);
            channel.eventLoop().submit(() -> channel.pipeline().addFirst(SecureTransport.HANDLER, ssl)).sync();
            ssl.handshakeFuture().get(30, TimeUnit.SECONDS);
            if (trust.presented == null || !channel.isActive()) throw new IllegalStateException("Incomplete TLS server verification");
            store.commit(original, trust.presented);
            channel.attr(SecureTransport.CLIENT_APPROVED).set(true);
        } catch (Exception ex) {
            connection.disconnect(Component.literal("SecureLogin: TLS server identity verification failed"));
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("SecureLogin: TLS server identity verification failed", ex);
        }
    }

    private ClientTls() {}
}
