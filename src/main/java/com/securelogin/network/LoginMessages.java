package com.securelogin.network;

import com.securelogin.network.LoginProtocol.Action;
import com.securelogin.network.LoginProtocol.Prompt;
import com.securelogin.network.LoginProtocol.Reply;
import com.securelogin.network.LoginProtocol.Stage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;

/** The Forge query index is outside the payload. Every inner message starts with its 16-byte query UUID. */
final class LoginMessages {
    static final int CODE_BYTES = 22;
    static final int CODE_COUNT = 10;
    static final int MAX_PROMPT = 16 + 1 + DeviceChallenge.WIRE_BYTES + 1 + CODE_COUNT * CODE_BYTES;
    static final int MAX_REPLY = 16 + 1 + 16 + DeviceChallenge.PUBLIC_KEY_BYTES
            + DeviceChallenge.SIGNATURE_BYTES + CredentialFields.MAX_BYTES;

    static void writePrompt(FriendlyByteBuf out, UUID query, Prompt prompt) {
        out.writeUUID(query);
        out.writeByte(prompt.stage().wire);
        out.writeBytes(prompt.challenge().encode());
        out.writeByte(prompt.codes().size());
        for (String code : prompt.codes()) writeCode(out, code);
    }

    static Prompt readPrompt(FriendlyByteBuf in) {
        Stage stage = Stage.decode(in.readUnsignedByte());
        var challenge = DeviceChallenge.decode(readFixed(in, DeviceChallenge.WIRE_BYTES));
        int count = in.readUnsignedByte();
        if ((count != 0 && (stage != Stage.SAVE_CODES || count != CODE_COUNT))
                || in.readableBytes() != count * CODE_BYTES) throw malformed();
        var codes = new ArrayList<String>(count);
        for (int i = 0; i < count; i++) codes.add(readCode(in));
        return new Prompt(challenge, stage, codes);
    }

    static void writeHeader(FriendlyByteBuf out, UUID query, Action action, UUID connectionId) {
        out.writeUUID(query);
        out.writeByte(action.wire);
        if (action != Action.WAIT) out.writeUUID(connectionId);
    }

    static void writeProof(FriendlyByteBuf out, byte[] key, byte[] signature) {
        if (!DeviceChallenge.hasSpkiEncoding(key) || signature == null || signature.length != DeviceChallenge.SIGNATURE_BYTES)
            throw malformed();
        out.writeBytes(key);
        out.writeBytes(signature);
    }

    static Reply readReply(FriendlyByteBuf in) {
        Action action = Action.decode(in.readUnsignedByte());
        UUID connectionId = action == Action.WAIT ? null : in.readUUID();
        if (action == Action.SUBMIT || action == Action.DEVICE_PROOF) {
            byte[] key = readFixed(in, DeviceChallenge.PUBLIC_KEY_BYTES);
            if (!DeviceChallenge.hasSpkiEncoding(key)) throw malformed();
            byte[] signature = readFixed(in, DeviceChallenge.SIGNATURE_BYTES);
            if (action == Action.DEVICE_PROOF) {
                if (in.isReadable()) throw malformed();
                return new Reply(action, connectionId, null, "", key, signature, "");
            }
            var credentials = CredentialFields.read(in);
            return new Reply(action, connectionId, credentials.password(), credentials.invite(), key, signature, "");
        }
        if (action == Action.SET_PASSWORD) {
            var fields = CredentialFields.read(in);
            if (!fields.invite().isEmpty()) {
                java.util.Arrays.fill(fields.password(), (char) 0);
                throw malformed();
            }
            return new Reply(action, connectionId, fields.password(), "", null, null, "");
        }
        String code = action == Action.RECOVER || action == Action.RESET_CODE ? readCode(in) : "";
        if (action == Action.TOTP || action == Action.RESET_TOTP) {
            code = in.readCharSequence(6, StandardCharsets.US_ASCII).toString();
            if (!code.matches("[0-9]{6}")) throw malformed();
        }
        if (in.isReadable()) throw malformed();
        return new Reply(action, connectionId, null, "", null, null, code);
    }

    static void writeCode(FriendlyByteBuf out, String value) {
        if (!validCode(value)) throw malformed();
        out.writeCharSequence(value, StandardCharsets.US_ASCII);
    }

    private static String readCode(FriendlyByteBuf in) {
        String value = in.readCharSequence(CODE_BYTES, StandardCharsets.US_ASCII).toString();
        if (!validCode(value)) throw malformed();
        return value;
    }

    static boolean validCode(String code) {
        if (code == null || code.length() != CODE_BYTES) return false;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_'))
                return false;
        }
        return true;
    }

    private static byte[] readFixed(FriendlyByteBuf in, int length) {
        byte[] value = new byte[length];
        in.readBytes(value);
        return value;
    }

    static IllegalArgumentException malformed() {
        return new IllegalArgumentException("Invalid SecureLogin login message");
    }

    private LoginMessages() {}
}
