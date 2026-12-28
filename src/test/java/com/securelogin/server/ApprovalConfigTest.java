package com.securelogin.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class ApprovalConfigTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void sameDeviceTakeoverDefaultsOnForNewAndExistingServers() throws IOException {
        Path dir = temp.getRoot().toPath();
        Path file = dir.resolve("approvals.properties");
        var fresh = ApprovalConfig.load(dir);
        assertTrue(fresh.allowSameDeviceTakeover());
        assertEquals(ApprovalConfig.Policy.DENY_NEW, fresh.policy());
        assertTrue(Files.readString(file).contains("allowSameDeviceTakeover=true"));

        String legacy = "duplicateLoginPolicy=REQUIRE_ONLINE_APPROVAL\nallowOnlineApproval=false\n";
        Files.writeString(file, legacy);
        var existing = ApprovalConfig.load(dir);
        assertTrue(existing.allowSameDeviceTakeover());
        assertEquals(ApprovalConfig.Policy.REQUIRE_ONLINE_APPROVAL, existing.policy());
        assertFalse(existing.enabled());
        assertEquals(legacy, Files.readString(file));
    }

    @Test public void takeoverCanBeDisabledIndependentlyAndRejectsMistypedValues() throws IOException {
        Path dir = temp.getRoot().toPath();
        Path file = dir.resolve("approvals.properties");
        for (var policy : ApprovalConfig.Policy.values()) {
            Files.writeString(file, "duplicateLoginPolicy=" + policy + "\nallowSameDeviceTakeover=false\n");
            var config = ApprovalConfig.load(dir);
            assertFalse(config.allowSameDeviceTakeover());
            assertTrue(config.enabled());
            assertEquals(policy, config.policy());
        }
        Files.writeString(file, "allowSameDeviceTakeover=fales\n");
        assertThrows(IllegalArgumentException.class, () -> ApprovalConfig.load(dir));
    }
}
