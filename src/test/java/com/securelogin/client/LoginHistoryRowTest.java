package com.securelogin.client;

import com.securelogin.network.Center;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class LoginHistoryRowTest {
    @Test public void preservesLegacyRowsAndActionIds() {
        assertEquals(2, Center.Action.HISTORY.ordinal());
        assertEquals(3, Center.Action.ALERTS.ordinal());
        assertEquals(17, Center.Action.ROTATE_KEY.ordinal());
        assertEquals(18, Center.Action.DEVICE_HISTORY.ordinal());
        assertFalse(Center.Action.DEVICE_HISTORY.needsPassword());
        var legacy = LoginHistoryRow.parse("123|JOINED");
        assertEquals(123L, legacy.at().toEpochMilli());
        assertNull(legacy.device());
        assertFalse(legacy.takeover());
        assertEquals("CREDENTIAL_DENIED", LoginHistoryRow.parse("456|CREDENTIAL_DENIED").event());
    }

    @Test public void usesSnapshotAndKeepsTakeoverSeparateFromLoginMethod() {
        var id = UUID.randomUUID();
        var row = LoginHistoryRow.parse("123|JOINED|" + id + "|家里的电脑|PASSWORDLESS_LOGIN|1");
        assertEquals("家里的电脑", row.name());
        assertEquals("PASSWORDLESS_LOGIN", row.method());
        assertEquals(id, row.device());
        assertTrue(row.takeover());
        assertFalse(LoginHistoryRow.parse("456|JOINED|" + id + "|Device|DEVICE_LOGIN|0").takeover());
    }

    @Test public void damagedRowsDoNotInventDeviceOrTakeoverInformation() {
        assertNull(LoginHistoryRow.parse("invalid|JOINED"));
        assertNull(LoginHistoryRow.parse(""));
        var id = UUID.randomUUID();
        for (var detail : new String[]{"x|Device|TOTP|1", id + "|line\nbreak|TOTP|1",
                id + "|Device|TOTP|2", id + "|name|TOTP|0|1", id + "|§cDevice|TOTP|0"})
            assertNull(LoginHistoryRow.parse("123|JOINED|" + detail).device());
        assertNull(LoginHistoryRow.parse("1|PASSWORD_RESET|" + id + "|Device|TOTP|1").device());
    }
}
