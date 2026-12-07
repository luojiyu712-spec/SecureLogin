package com.securelogin.client;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CredentialInputTest {
    @Test public void clipboardIncludesWarningAndPreservesOneCodePerLine() {
        var codes = java.util.stream.IntStream.range(0, 10).mapToObj(i -> "A".repeat(21)+i).toList();
        String[] lines = RecoveryCodeCopy.format("Keep codes private", codes).split("\n");
        assertEquals("Keep codes private", lines[0]);
        assertEquals("", lines[1]);
        assertEquals(codes, java.util.Arrays.asList(lines).subList(2,lines.length));
    }

    @Test public void oneTimeCodesAndMigrationTokensAreExactAndDistinct() {
        var codes = new ArrayList<String>();
        for (int i = 0; i < 10; i++) codes.add("x".repeat(21) + i);
        assertTrue(CredentialInput.validCodes(codes));
        assertFalse(CredentialInput.validCodes(List.of()));
        codes.set(1, codes.get(0));
        assertFalse(CredentialInput.validCodes(codes));
        assertFalse(CredentialInput.validRecoveryCode("a".repeat(21) + "="));
        assertFalse(CredentialInput.validRecoveryCode("a".repeat(21)));
        assertTrue(CredentialInput.validToken("_-".repeat(16)));
        assertFalse(CredentialInput.validToken("a".repeat(31) + " "));
    }

    @Test public void countsUnicodeCodePointsWithoutNormalizationOrTruncation() {
        String minimum = "🌲".repeat(12);
        assertNull(CredentialInput.error(minimum, minimum, "", false, false));
        String maximum = "🌲".repeat(128);
        assertNull(CredentialInput.error(maximum, maximum, "", false, false));
        assertEquals("securelogin.password_length", CredentialInput.error(maximum + "x", "", "", true, false));
        assertEquals("securelogin.password_length", CredentialInput.error("x".repeat(11), "", "", true, false));
        assertEquals("securelogin.password_length", CredentialInput.error("x".repeat(12) + (char) 0xd800, "", "", true, false));
    }

    @Test public void comparesConfirmationExactlyAndChecksOptionalInvite() {
        String value = "   0123456789   ";
        assertEquals("securelogin.password_mismatch", CredentialInput.error(value, value.strip(), "", false, false));
        assertNull(CredentialInput.error(value, "", "", true, false));
        assertEquals("securelogin.invite_invalid", CredentialInput.error(value, value, "x", false, false));
        assertNull(CredentialInput.error(value, value, "_-".repeat(16), false, false));
    }

    @Test public void requiresInviteOnlyWhenServerRequestsIt() {
        String password = "twelve chars";
        assertNull(CredentialInput.error(password, password, "", false, false));
        assertEquals("securelogin.invite_missing", CredentialInput.error(password, password, "", false, true));
        assertEquals("securelogin.invite_invalid", CredentialInput.error(password, password, "short", false, true));
        assertNull(CredentialInput.error(password, password, "_-".repeat(16), false, true));
    }
}
