package com.securelogin.network;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import net.minecraft.network.FriendlyByteBuf;

/** Length-delimited password and invitation or migration token at the end of a credential submission. */
final class CredentialFields {
    private static final int MAX_PASSWORD_BYTES = 512;
    private static final int MAX_INVITE_BYTES = 128;
    static final int MAX_BYTES = 3 + MAX_PASSWORD_BYTES + MAX_INVITE_BYTES;

    static void write(FriendlyByteBuf out, String password, String invite) {
        if (password.length() > 256 || invite.length() > MAX_INVITE_BYTES) throw malformed();
        ByteBuffer encoded;
        try {
            encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(password));
        } catch (CharacterCodingException error) {
            throw malformed();
        }
        try {
            if (encoded.remaining() > MAX_PASSWORD_BYTES) throw malformed();
            out.writeShort(encoded.remaining());
            out.writeBytes(encoded);
        } finally {
            if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
        }
        out.writeByte(invite.length());
        for (int i = 0; i < invite.length(); i++) {
            char c = invite.charAt(i);
            if (c < 33 || c > 126) throw malformed();
            out.writeByte(c);
        }
    }

    record Submission(char[] password, String invite) {}

    static Submission read(FriendlyByteBuf in) {
        int length = in.readUnsignedShort();
        if (length > MAX_PASSWORD_BYTES || in.readableBytes() < length + 1) throw malformed();
        ByteBuffer password = in.nioBuffer(in.readerIndex(), length);
        in.skipBytes(length);
        int inviteLength = in.readUnsignedByte();
        if (inviteLength > MAX_INVITE_BYTES || in.readableBytes() != inviteLength) throw malformed();
        for (int i = 0; i < inviteLength; i++) {
            int c = in.getUnsignedByte(in.readerIndex() + i);
            if (c < 33 || c > 126) throw malformed();
        }
        String invite = in.readCharSequence(inviteLength, StandardCharsets.US_ASCII).toString();
        try {
            CharBuffer decoded = StandardCharsets.UTF_8.newDecoder().decode(password);
            char[] chars = new char[decoded.remaining()];
            decoded.get(chars);
            if (decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
            return new Submission(chars, invite);
        } catch (CharacterCodingException error) {
            throw malformed();
        }
    }

    private static IllegalArgumentException malformed() {
        return new IllegalArgumentException("Invalid credential field encoding");
    }

    private CredentialFields() {}
}
