package com.securelogin.transport;

import io.netty.buffer.ByteBuf;
import io.netty.channel.*;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.AttributeKey;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.*;
import net.minecraft.network.Connection;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.fml.loading.FMLPaths;

public final class SecureTransport {
    static final String HANDLER = "securelogin_tls";
    static final AttributeKey<Boolean> CLIENT_APPROVED = AttributeKey.valueOf("securelogin.client_pin_verified");
    private static final AttributeKey<Runnable> PRELOGIN_CLEANUP = AttributeKey.valueOf("securelogin.prelogin_cleanup");
    private static volatile ServerEngine server;
    private record ServerEngine(SSLContext context, ThreadPoolExecutor tasks, Semaphore slots, Semaphore prelogin) {}

    static ThreadPoolExecutor workers(String name, int count) {
        var pool = new ThreadPoolExecutor(count, count, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
                task -> { Thread thread = new Thread(task, name); thread.setDaemon(true); return thread; },
                new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    public static synchronized void start(ServerAboutToStartEvent event) {
        if (!event.getServer().isDedicatedServer()) return;
        try {
            var path = FMLPaths.CONFIGDIR.get().resolve("securelogin/identity");
            server = new ServerEngine(TlsIdentity.load(path), workers("SecureLogin TLS", 2), new Semaphore(32), new Semaphore(100));
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot load SecureLogin TLS identity", ex);
        }
    }

    public static synchronized void stop() {
        ServerEngine previous = server;
        server = null;
        if (previous != null) previous.tasks.shutdownNow();
    }

    public static boolean isProtected(Connection connection) {
        Channel ch = connection.channel();
        if (ch == null || !ch.isActive()) return false;
        if (!(ch.pipeline().get(HANDLER) instanceof SslHandler ssl) || !ssl.handshakeFuture().isSuccess()) return false;
        if (!"TLSv1.3".equals(ssl.engine().getSession().getProtocol())) return false;
        return !ssl.engine().getUseClientMode() || Boolean.TRUE.equals(ch.attr(CLIENT_APPROVED).get());
    }

    /** Returns the identity negotiated on this particular TLS connection on either side of LOGIN. */
    public static String serverFingerprint(Connection connection) {
        if (!isProtected(connection)) throw new IllegalStateException("Login TLS is unavailable");
        SslHandler ssl = (SslHandler) connection.channel().pipeline().get(HANDLER);
        if (ssl == null) throw new IllegalStateException("Login TLS closed");
        return serverFingerprint(ssl.engine());
    }

    static String serverFingerprint(SSLEngine engine) {
        try {
            SSLSession session = engine.getSession();
            var certificates = engine.getUseClientMode() ? session.getPeerCertificates() : session.getLocalCertificates();
            if (certificates == null || certificates.length == 0 || !(certificates[0] instanceof X509Certificate leaf))
                throw new IllegalStateException("Login TLS server certificate unavailable");
            return TlsIdentity.fingerprint(leaf);
        } catch (SSLPeerUnverifiedException | GeneralSecurityException failure) {
            throw new IllegalStateException("Login TLS server identity unavailable", failure);
        }
    }

    static SslHandler handler(SSLContext context, boolean client, Executor tasks) {
        SSLEngine engine = context.createSSLEngine();
        engine.setUseClientMode(client);
        engine.setEnabledProtocols(new String[] {"TLSv1.3"});
        SslHandler handler = new SslHandler(engine, tasks);
        handler.setHandshakeTimeoutMillis(28_000);
        return handler;
    }

    public static void configureServer(ChannelPipeline pipeline) {
        // Before Minecraft has a LOGIN listener, slow byte trickles must not keep a socket forever.
        Channel ch = pipeline.channel();
        ServerEngine instance = server;
        if (instance != null) {
            if (!instance.prelogin.tryAcquire()) {
                ch.close();
                return;
            }
            var deadline = ch.eventLoop().schedule(() -> { ch.close(); }, 30, TimeUnit.SECONDS);
            ch.attr(PRELOGIN_CLEANUP).set(() -> {
                deadline.cancel(false);
                instance.prelogin.release();
            });
            ch.closeFuture().addListener(done -> receivedIntention(ch));
        }
        pipeline.addFirst("securelogin_detect", new ByteToMessageDecoder() {
            @Override protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {
                if (!in.isReadable()) return;
                // Status ping and legacy ping stay readable without TLS. LOGIN checks the actual handler.
                if (in.getUnsignedByte(in.readerIndex()) != 22) {
                    ctx.pipeline().remove(this);
                    return;
                }
                if (in.readableBytes() < 2) return;
                // A vanilla frame of length 22 begins with 0x16, followed by packet ID 0.
                if (in.getUnsignedByte(in.readerIndex() + 1) != 3) {
                    ctx.pipeline().remove(this);
                    return;
                }
                if (in.readableBytes() < 5) return;
                ServerEngine current = server;
                if (!SslHandler.isEncrypted(in)) {
                    ctx.pipeline().remove(this);
                    return;
                }
                if (current == null || !current.slots.tryAcquire()) {
                    ctx.close();
                    return;
                }
                AtomicBoolean released = new AtomicBoolean();
                Runnable release = () -> { if (released.compareAndSet(false, true)) current.slots.release(); };
                ctx.channel().closeFuture().addListener(done -> release.run());
                try {
                    var ssl = handler(current.context, false, current.tasks);
                    ssl.handshakeFuture().addListener(done -> {
                        release.run();
                        if (!done.isSuccess()) ctx.close();
                    });
                    // Inserting AFTER the detector forwards its unread ClientHello into the SSL handler on removal.
                    ctx.pipeline().addAfter(ctx.name(), HANDLER, ssl);
                    ctx.pipeline().remove(this);
                } catch (RuntimeException ex) {
                    release.run();
                    ctx.close();
                    throw ex;
                }
            }
        });
    }

    /** A dead peer can stall vanilla's disconnect write and leave the new login in DELAY_ACCEPT. */
    public static void closeReplacedChannel(Channel old) {
        if (!old.isOpen()) return;
        // Give the disconnect packet a chance to flush, then let Netty close TLS asynchronously.
        // Capture only the exact old channel, never look up a later session by player name or UUID.
        old.eventLoop().schedule(() -> {
            if (old.isOpen()) old.close();
        }, 1, TimeUnit.SECONDS);
    }

    public static void receivedIntention(Channel ch) {
        Runnable cleanup = ch.attr(PRELOGIN_CLEANUP).getAndSet(null);
        if (cleanup != null) cleanup.run();
    }

    private SecureTransport() {}
}
