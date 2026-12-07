package com.securelogin.network;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;
import static org.junit.Assert.*;

public class CredentialFieldsTest {
    @Test public void unicodeBoundaryRoundTripsWithoutTruncation() {
        String input = "🐾".repeat(128);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            CredentialFields.write(buf, input, "Invite_01");
            var decoded = CredentialFields.read(buf);
            assertArrayEquals(input.toCharArray(), decoded.password());
            assertEquals("Invite_01", decoded.invite());
            assertFalse(buf.isReadable());
        } finally { buf.release(); }
    }

    @Test public void malformedUtf8AndTrailingDataAreRejected() {
        for (byte[] bytes : new byte[][]{{0,2,(byte)0xc0,(byte)0x80,0}, {0,1,65,0,31},
                {2,1,0}, {0,0,1,32}}) {
            var buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes));
            try { assertThrows(IllegalArgumentException.class, () -> CredentialFields.read(buf)); }
            finally { buf.release(); }
        }
    }
}
