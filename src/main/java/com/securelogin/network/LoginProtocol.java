package com.securelogin.network;

import com.securelogin.client.LoginScreen;
import com.securelogin.server.AdmissionGate.Query;
import com.securelogin.server.LoginService;
import com.securelogin.transport.SecureTransport;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.LoginWrapper;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;

public final class LoginProtocol {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("securelogin", "login");
    private static final String VERSION = Integer.toString(DeviceChallenge.VERSION);

    public enum Stage {
        CREDENTIALS(0), SAVE_CODES(1), RECOVERY(2), WAIT_DEVICE(3), WAIT_REPLACE(4), RECOVERY_ONLINE(5), RESET_PASSWORD(6), CHECK_DEVICE(7);

        final int wire;
        Stage(int wire) { this.wire = wire; }
        static Stage decode(int wire) {
            for (Stage value : values()) if (value.wire == wire) return value;
            throw LoginMessages.malformed();
        }
    }

    public enum Action {
        WAIT(0), SUBMIT(1), CONFIRM_SAVED(2), RECOVER(3), REQUEST(4), TOTP(5), RESET_CODE(6), RESET_TOTP(7), SET_PASSWORD(8), DEVICE_PROOF(9);

        final int wire;
        Action(int wire) { this.wire = wire; }
        static Action decode(int wire) {
            for (Action value : values()) if (value.wire == wire) return value;
            throw LoginMessages.malformed();
        }
    }

    public record Prompt(DeviceChallenge challenge, Stage stage, List<String> codes) {
        public Prompt {
            Objects.requireNonNull(challenge);
            Objects.requireNonNull(stage);
            codes = List.copyOf(codes);
            if (!codes.isEmpty() && (stage != Stage.SAVE_CODES || codes.size() != LoginMessages.CODE_COUNT
                    || codes.stream().distinct().count() != codes.size() || !codes.stream().allMatch(LoginMessages::validCode)))
                throw LoginMessages.malformed();
        }
        @Override public String toString() { return "SecureLogin prompt " + stage; }
    }

    /** Ownership of the decoded password array transfers to the server's login service. */
    public record Reply(Action action, UUID connectionId, char[] password, String invite,
                        byte[] publicKey, byte[] signature, String code) {
        @Override public String toString() { return "SecureLogin reply " + action; }
    }

    public static void register() {
        var channel = NetworkRegistry.ChannelBuilder.named(ID)
                .networkProtocolVersion(() -> VERSION)
                .clientAcceptedVersions(v -> VERSION.equals(v) || NetworkRegistry.ABSENT.version().equals(v)
                        || NetworkRegistry.ACCEPTVANILLA.equals(v)).serverAcceptedVersions(VERSION::equals)
                .eventNetworkChannel();
        channel.addListener(LoginProtocol::receive);
    }

    public static void send(Connection connection, Query query, DeviceChallenge challenge, Stage stage, List<String> codes) {
        var inner = new FriendlyByteBuf(Unpooled.buffer(LoginMessages.MAX_PROMPT));
        try {
            requireServerIdentity(connection, challenge);
            LoginMessages.writePrompt(inner, query.challenge(), new Prompt(challenge, stage, codes));
            // The vanilla login query wraps Forge's named channel and the length of its inner payload.
            var wrapped = new FriendlyByteBuf(Unpooled.buffer());
            wrapped.writeResourceLocation(ID);
            wrapped.writeVarInt(inner.readableBytes());
            wrapped.writeBytes(inner);
            connection.send(new ClientboundCustomQueryPacket(query.index(), LoginWrapper.WRAPPER, wrapped));
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            reject(connection);
        } finally {
            inner.setZero(0, inner.writerIndex());
            inner.release();
        }
    }

    private static void receive(NetworkEvent.LoginPayloadEvent event) {
        var ctx = event.getSource().get();
        ctx.setPacketHandled(true);
        var connection = ctx.getNetworkManager();
        var bytes = event.getPayload();
        int index = event.getLoginIndex();
        if (index >= 0 || bytes == null || !SecureTransport.isProtected(connection)) {
            reject(connection);
            return;
        }
        int start = bytes.readerIndex(), size = bytes.readableBytes();
        if (size < 17 || size > LoginMessages.MAX_REPLY) {
            reject(connection);
            return;
        }
        try {
            UUID query = bytes.readUUID();
            if (ctx.getDirection() == NetworkDirection.LOGIN_TO_CLIENT && size <= LoginMessages.MAX_PROMPT) {
                Prompt prompt = LoginMessages.readPrompt(bytes);
                requireServerIdentity(connection, prompt.challenge());
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                        ctx.enqueueWork(() -> LoginScreen.answer(ctx, query, prompt)));
            } else if (ctx.getDirection() == NetworkDirection.LOGIN_TO_SERVER
                    && connection.getPacketListener() instanceof ServerLoginPacketListenerImpl) {
                LoginService.reply(connection, new Query(index, query), LoginMessages.readReply(bytes));
            } else {
                reject(connection);
            }
        } catch (IllegalArgumentException | IllegalStateException | IndexOutOfBoundsException malformed) {
            reject(connection);
        } finally {
            bytes.setZero(start, size);
        }
    }

    private static void requireServerIdentity(Connection connection, DeviceChallenge challenge) {
        if (!SecureTransport.serverFingerprint(connection).equals(challenge.serverFingerprint()))
            throw new IllegalArgumentException("Device challenge TLS identity mismatch");
    }

    public static void respondWait(NetworkEvent.Context ctx, UUID query) {
        respond(ctx, query, Action.WAIT, null, out -> {});
    }

    public static void submit(NetworkEvent.Context ctx, UUID query, DeviceChallenge challenge,
                              String password, String invite, byte[] publicKey, byte[] signature) {
        respond(ctx, query, Action.SUBMIT, challenge.connectionId(), out -> {
            requireServerIdentity(ctx.getNetworkManager(), challenge);
            LoginMessages.writeProof(out, publicKey, signature);
            CredentialFields.write(out, password, invite);
        });
    }

    public static void deviceProof(NetworkEvent.Context ctx, UUID query, DeviceChallenge challenge, byte[] key, byte[] signature) {
        respond(ctx, query, Action.DEVICE_PROOF, challenge.connectionId(), out -> {
            requireServerIdentity(ctx.getNetworkManager(), challenge);
            LoginMessages.writeProof(out, key, signature);
        });
    }

    public static void resetFactor(NetworkEvent.Context ctx, UUID query, UUID connectionId, String code) {
        if (code.matches("[0-9]{6}")) {
            respond(ctx, query, Action.RESET_TOTP, connectionId, out -> out.writeCharSequence(code, java.nio.charset.StandardCharsets.US_ASCII));
        } else respond(ctx, query, Action.RESET_CODE, connectionId, out -> LoginMessages.writeCode(out, code));
    }

    public static void setPassword(NetworkEvent.Context ctx, UUID query, UUID connectionId, String password) {
        respond(ctx, query, Action.SET_PASSWORD, connectionId, out -> CredentialFields.write(out, password, ""));
    }

    public static void request(NetworkEvent.Context ctx, UUID query, UUID connectionId) {
        respond(ctx, query, Action.REQUEST, connectionId, out -> {});
    }

    public static void confirmSaved(NetworkEvent.Context ctx, UUID query, UUID connectionId) {
        respond(ctx, query, Action.CONFIRM_SAVED, connectionId, out -> {});
    }

    public static void recover(NetworkEvent.Context ctx, UUID query, UUID connectionId, String code) {
        if (code.matches("[0-9]{6}")) {
            respond(ctx, query, Action.TOTP, connectionId, out -> out.writeCharSequence(code, java.nio.charset.StandardCharsets.US_ASCII));
        } else respond(ctx, query, Action.RECOVER, connectionId, out -> LoginMessages.writeCode(out, code));
    }

    private static void respond(NetworkEvent.Context ctx, UUID query, Action action, UUID connectionId,
                                Consumer<FriendlyByteBuf> writeBody) {
        if (!SecureTransport.isProtected(ctx.getNetworkManager())) {
            reject(ctx.getNetworkManager());
            return;
        }
        var out = new FriendlyByteBuf(Unpooled.buffer(LoginMessages.MAX_REPLY));
        try {
            LoginMessages.writeHeader(out, query, action, connectionId);
            writeBody.accept(out);
            ctx.getPacketDispatcher().sendPacket(ID, out);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            reject(ctx.getNetworkManager());
        } finally {
            // Forge's LOGIN dispatcher copies our inner message synchronously.
            out.setZero(0, out.writerIndex());
            out.release();
        }
    }

    private static void reject(Connection connection) {
        connection.disconnect(Component.translatable("securelogin.denied"));
    }

    private LoginProtocol() {}
}
