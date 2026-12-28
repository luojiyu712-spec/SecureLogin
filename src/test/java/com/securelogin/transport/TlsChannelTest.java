package com.securelogin.transport;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.SslHandler;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

import javax.net.ssl.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class TlsChannelTest {
    @ClassRule public static final TemporaryFolder TEMP = new TemporaryFolder();
    private static SSLContext original, rotated;
    private static String pin;

    @BeforeClass public static void identities() throws Exception {
        Path path = TEMP.getRoot().toPath();
        original = TlsIdentity.load(path.resolve("original"));
        rotated = TlsIdentity.load(path.resolve("rotated"));
        // Reopening must load the same identity.
        original = TlsIdentity.load(path.resolve("original"));
        pin = Files.readString(path.resolve("original/spki.sha256")).strip();
    }

    private static SslHandler engine(SSLContext context, boolean client) {
        SSLEngine engine = context.createSSLEngine();
        engine.setEnabledProtocols(new String[]{"TLSv1.3"});
        engine.setUseClientMode(client);
        return new SslHandler(engine);
    }

    private static final class Pair implements AutoCloseable {
        final SslHandler c, s;
        final EmbeddedChannel client, server;
        Pair(SSLContext identity, String expected, PinnedTrust.Confirm confirm) throws Exception {
            var trust = new PinnedTrust(expected, confirm);
            SSLContext clientContext = SSLContext.getInstance("TLSv1.3");
            clientContext.init(null, new TrustManager[]{trust}, null);
            c = engine(clientContext, true);
            s = engine(identity, false);
            server = new EmbeddedChannel(s);
            client = new EmbeddedChannel(c);
        }

        boolean transfer(EmbeddedChannel from, EmbeddedChannel to) {
            boolean progressed = false;
            ByteBuf packet;
            while ((packet = from.readOutbound()) != null) {
                progressed = true;
                try {
                    while (packet.isReadable()) {
                        int n = Math.min(packet.readableBytes(), 29);
                        to.writeInbound(packet.readRetainedSlice(n));
                    }
                } finally { packet.release(); }
            }
            return progressed;
        }

        void handshake() throws SSLException {
            for (int turns = 0; turns < 128; turns++) {
                client.runPendingTasks();
                server.runPendingTasks();
                boolean progress = transfer(client, server);
                progress |= transfer(server, client);
                if (!progress && c.handshakeFuture().isSuccess() && s.handshakeFuture().isSuccess()) return;
                for (var h : new SslHandler[]{c,s}) {
                    if (h.handshakeFuture().cause() != null) throw new SSLException(h.handshakeFuture().cause());
                }
            }
            fail("TLS engine did not complete its handshake");
        }

        @Override public void close() {
            for (var channel : new EmbeddedChannel[]{client, server}) {
                try { channel.finishAndReleaseAll(); } catch (RuntimeException ignored) { /* rejected TLS sessions */ }
            }
        }
    }

    @Test public void takeoverClosesOnlyTheReplacedTlsChannelAfterDisconnectGrace() throws Exception {
        try (Pair old = new Pair(original, pin, p -> false);
             Pair next = new Pair(original, pin, p -> false)) {
            old.handshake();
            next.handshake();
            old.server.freezeTime();
            // Leave vanilla's disconnect write pending. Its completion callback cannot close the socket.
            old.server.pipeline().addFirst(new ChannelOutboundHandlerAdapter() {
                @Override public void flush(ChannelHandlerContext ctx) {
                    ctx.pipeline().remove(this);
                }
            });
            var pending = old.server.writeAndFlush(Unpooled.wrappedBuffer(new byte[]{1}));
            assertFalse(pending.isDone());
            SecureTransport.closeReplacedChannel(old.server);
            old.server.advanceTimeBy(999, TimeUnit.MILLISECONDS);
            old.server.runScheduledPendingTasks();
            assertTrue(old.server.isOpen());
            assertFalse(pending.isDone());
            old.server.advanceTimeBy(1, TimeUnit.MILLISECONDS);
            old.server.runScheduledPendingTasks();
            assertFalse(old.server.isOpen());
            assertTrue(pending.isDone());
            assertTrue(next.server.isActive());
            SecureTransport.closeReplacedChannel(old.server);
        }
    }

    @Test public void originalPinSurvivesRestartAndRotationRequiresConfirmation() throws Exception {
        try (Pair ok = new Pair(original, pin, p -> { throw new AssertionError("unexpected prompt"); })) {
            ok.handshake();
            assertEquals("TLSv1.3", ok.c.engine().getSession().getProtocol());
            assertEquals(pin, SecureTransport.serverFingerprint(ok.c.engine()));
            assertEquals(pin, SecureTransport.serverFingerprint(ok.s.engine()));
        }
        try (Pair rejected = new Pair(rotated, pin, p -> false)) {
            assertThrows(Exception.class, rejected::handshake);
            assertFalse(rejected.c.handshakeFuture().isSuccess());
        }
        String[] seen = {null};
        try (Pair accepted = new Pair(rotated, pin, p -> { seen[0] = p; return true; })) {
            accepted.handshake();
            assertNotNull(seen[0]);
            assertNotEquals(pin, seen[0]);
            assertEquals(seen[0], SecureTransport.serverFingerprint(accepted.c.engine()));
            assertEquals(seen[0], SecureTransport.serverFingerprint(accepted.s.engine()));
        }
    }

    @Test public void repeatedRecordIsRejected() throws Exception { rejectInvalidRecord(false); }
    @Test public void modifiedRecordIsRejected() throws Exception { rejectInvalidRecord(true); }

    private void rejectInvalidRecord(boolean modify) throws Exception {
        byte[] message = "SecureLogin fixture password, never a credential".getBytes(StandardCharsets.UTF_8);
        try (Pair pair = new Pair(original, pin, p -> false)) {
            pair.handshake();
            pair.client.writeOutbound(Unpooled.wrappedBuffer(message));
            ByteBuf encrypted = pair.client.readOutbound();
            assertNotNull(encrypted);
            byte[] wire = new byte[encrypted.readableBytes()];
            encrypted.readBytes(wire);
            encrypted.release();
            assertFalse(new String(wire, StandardCharsets.ISO_8859_1).contains(new String(message, StandardCharsets.UTF_8)));
            if (modify) {
                wire[wire.length - 1] ^= 1;
            } else {
                pair.server.writeInbound(Unpooled.wrappedBuffer(wire.clone()));
                ByteBuf clear = pair.server.readInbound();
                try {
                    byte[] received = new byte[clear.readableBytes()];
                    clear.readBytes(received);
                    assertArrayEquals(message, received);
                } finally { clear.release(); }
            }
            var error = assertThrows(Exception.class, () -> pair.server.writeInbound(Unpooled.wrappedBuffer(wire)));
            Throwable cause = error;
            while (cause != null && !(cause instanceof SSLException)) cause = cause.getCause();
            assertNotNull("Expected failure from the TLS engine", cause);
            assertNull(pair.server.readInbound());
        }
    }

    @Test public void stalePinDecisionCannotOverwriteAnotherApproval() throws Exception {
        Path home = TEMP.newFolder().toPath();
        PinStore store = new PinStore(home, "example.test:25565");
        assertNull(store.read());
        store.commit(null, pin);
        assertEquals(pin, store.read());
        String other = "a".repeat(64);
        assertThrows(IOException.class, () -> store.commit(null, other));
        assertEquals(pin, store.read());
        store.commit(pin, other);
        assertEquals(other, store.read());
    }

    @Test public void length22StatusIntentionPassesThroughUnchanged() {
        EmbeddedChannel channel = new EmbeddedChannel();
        SecureTransport.configureServer(channel.pipeline());
        // Protocol 763, 15-byte hostname, port 25565, STATUS.
        ByteBuf frame = Unpooled.buffer().writeByte(22).writeByte(0).writeBytes(new byte[]{(byte) 0xfb, 5, 15});
        frame.writeCharSequence("status.test.lan", StandardCharsets.US_ASCII);
        frame.writeShort(25565).writeByte(1);
        byte[] expected = new byte[frame.readableBytes()];
        frame.getBytes(frame.readerIndex(), expected);
        assertEquals(23, expected.length);
        try {
            assertFalse(channel.writeInbound(frame.readRetainedSlice(1)));
            assertTrue(channel.writeInbound(frame.readRetainedSlice(frame.readableBytes())));
            ByteBuf actual = channel.readInbound();
            try {
                byte[] bytes = new byte[actual.readableBytes()];
                actual.readBytes(bytes);
                assertArrayEquals(expected, bytes);
            } finally { actual.release(); }
            assertNull(channel.pipeline().get(SecureTransport.HANDLER));
        } finally {
            frame.release();
            channel.finishAndReleaseAll();
        }
    }
}
