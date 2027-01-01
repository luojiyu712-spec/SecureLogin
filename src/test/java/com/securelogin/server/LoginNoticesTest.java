package com.securelogin.server;

import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public class LoginNoticesTest {
    @Test public void limitsFailedChecksPerSessionWithoutMaskingPasswordResets() {
        var session = new LoginNotices();
        long minute = TimeUnit.MINUTES.toNanos(1);
        assertNull(session.next("JOINED", 0));
        assertEquals("credentials", session.next("CREDENTIAL_DENIED", 0));
        assertNull(session.next("CREDENTIAL_DENIED", 1));
        assertEquals("reset", session.next("PASSWORD_RESET", 2));
        assertNull(session.next("SECOND_FACTOR_DENIED", minute - 1));
        assertEquals("factor", session.next("SECOND_FACTOR_DENIED", minute));
        assertEquals("credentials", new LoginNotices().next("CREDENTIAL_DENIED", minute));
    }

    @Test public void usesElapsedTimeEvenAcrossNanoTimeWrap() {
        var session = new LoginNotices();
        assertEquals("factor", session.next("SECOND_FACTOR_DENIED", Long.MAX_VALUE));
        assertNull(session.next("CREDENTIAL_DENIED", Long.MIN_VALUE));
        assertEquals("credentials", session.next("CREDENTIAL_DENIED", Long.MIN_VALUE + TimeUnit.MINUTES.toNanos(1)));
    }
}
