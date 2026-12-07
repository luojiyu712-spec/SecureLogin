package com.securelogin.network;

import com.securelogin.network.LoginProtocol.*;
import io.netty.buffer.Unpooled;
import java.security.KeyPairGenerator;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;
import static org.junit.Assert.*;

public class LoginMessagesTest {
    private static final UUID QUERY = UUID.randomUUID();
    private static final DeviceChallenge CHALLENGE = DeviceChallenge.create("12".repeat(32), UUID.randomUUID(),
            DeviceChallenge.Mode.REGISTER, 100);
    private static final List<String> CODES = IntStream.range(0, 10).mapToObj(i -> "S".repeat(20) + i + "Q").toList();

    @Test public void allStagesRoundTripWithSeparateQueryAndStableContext() {
        for (Prompt prompt : List.of(new Prompt(CHALLENGE, Stage.CREDENTIALS, List.of()),
                new Prompt(CHALLENGE, Stage.SAVE_CODES, CODES), new Prompt(CHALLENGE, Stage.SAVE_CODES, List.of()),
                new Prompt(CHALLENGE, Stage.RECOVERY, List.of()))) {
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                LoginMessages.writePrompt(buffer, QUERY, prompt);
                assertTrue(buffer.readableBytes() <= LoginMessages.MAX_PROMPT);
                assertEquals(QUERY, buffer.readUUID());
                assertEquals(prompt, LoginMessages.readPrompt(buffer));
                assertFalse(buffer.isReadable());
                assertFalse(prompt.toString().contains(CODES.get(0)));
            } finally { buffer.release(); }
        }
    }

    @Test public void codesRequireExactlyTenDistinctValuesAndDisplayStage() {
        assertThrows(IllegalArgumentException.class, () -> new Prompt(CHALLENGE, Stage.RECOVERY, CODES));
        assertThrows(IllegalArgumentException.class, () -> new Prompt(CHALLENGE, Stage.SAVE_CODES, CODES.subList(0, 9)));
        assertThrows(IllegalArgumentException.class, () -> new Prompt(CHALLENGE, Stage.SAVE_CODES,
                java.util.Collections.nCopies(10, CODES.get(0))));
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            LoginMessages.writePrompt(buf, QUERY, new Prompt(CHALLENGE, Stage.SAVE_CODES, CODES));
            int length = buf.writerIndex();
            for (int i = 17; i < length; i++) {
                var truncated = new FriendlyByteBuf(buf.slice(16, i - 16));
                assertThrows(RuntimeException.class, () -> LoginMessages.readPrompt(truncated));
            }
            buf.writeByte(0);
            assertThrows(IllegalArgumentException.class, () -> LoginMessages.readPrompt(new FriendlyByteBuf(buf.slice(16, length - 15))));
            buf.setByte(length - 1, 0x81);
            assertThrows(IllegalArgumentException.class, () -> LoginMessages.readPrompt(new FriendlyByteBuf(buf.slice(16, length - 16))));
        } finally { buf.release(); }
    }

    @Test public void submissionRejectsTruncationAndSurplusAndReadsBoundedFields() throws Exception {
        byte[] publicKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded();
        byte[] signature = new byte[64];
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            LoginMessages.writeHeader(buf, QUERY, Action.SUBMIT, CHALLENGE.connectionId());
            LoginMessages.writeProof(buf, publicKey, signature);
            CredentialFields.write(buf, "test-passphrase", "x".repeat(32));
            int length = buf.writerIndex();
            for (int i = 16; i < length; i++) {
                var truncated = new FriendlyByteBuf(buf.slice(16, i - 16));
                assertThrows(RuntimeException.class, () -> LoginMessages.readReply(truncated));
            }
            buf.writeByte(0);
            assertThrows(IllegalArgumentException.class, () -> LoginMessages.readReply(new FriendlyByteBuf(buf.slice(16, length - 15))));
            var reply = LoginMessages.readReply(new FriendlyByteBuf(buf.slice(16, length - 16)));
            assertEquals(Action.SUBMIT, reply.action());
            assertEquals(CHALLENGE.connectionId(), reply.connectionId());
            assertArrayEquals("test-passphrase".toCharArray(), reply.password());
            assertEquals("x".repeat(32), reply.invite());
            assertArrayEquals(publicKey, reply.publicKey());
            assertArrayEquals(signature, reply.signature());
            assertFalse(reply.toString().contains(reply.invite()));
        } finally { buf.release(); }
    }

    @Test public void passwordlessProofHasNoCredentialFieldsAndRejectsTrailingData() throws Exception {
        byte[] key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded();
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            LoginMessages.writeHeader(buf, QUERY, Action.DEVICE_PROOF, CHALLENGE.connectionId());
            LoginMessages.writeProof(buf, key, new byte[64]);
            assertEquals(QUERY, buf.readUUID());
            int start = buf.readerIndex();
            var reply = LoginMessages.readReply(buf);
            assertArrayEquals(key, reply.publicKey());
            assertNull(reply.password());
            assertEquals(CHALLENGE.connectionId(), reply.connectionId());
            assertFalse(buf.isReadable());
            buf.writeByte(0);
            buf.readerIndex(start);
            assertThrows(IllegalArgumentException.class, () -> LoginMessages.readReply(buf));
        } finally { buf.release(); }
    }

    @Test public void waitConfirmationAndRecoveryEachHaveAnExactShape() {
        for (Action action : List.of(Action.WAIT, Action.CONFIRM_SAVED, Action.RECOVER, Action.TOTP)) {
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                LoginMessages.writeHeader(buf, QUERY, action, CHALLENGE.connectionId());
                if (action == Action.RECOVER) LoginMessages.writeCode(buf, CODES.get(0));
                if (action == Action.TOTP) buf.writeCharSequence("012345", java.nio.charset.StandardCharsets.US_ASCII);
                assertEquals(QUERY, buf.readUUID());
                var reply = LoginMessages.readReply(buf);
                assertEquals(action, reply.action());
                assertEquals(action == Action.WAIT ? null : CHALLENGE.connectionId(), reply.connectionId());
                assertEquals(action == Action.RECOVER ? CODES.get(0) : action == Action.TOTP ? "012345" : "", reply.code());
                if (action == Action.WAIT) assertEquals(17, buf.writerIndex());
                buf.writeByte(0);
                buf.readerIndex(16);
                assertThrows(IllegalArgumentException.class, () -> LoginMessages.readReply(buf));
            } finally { buf.release(); }
        }
    }
}
