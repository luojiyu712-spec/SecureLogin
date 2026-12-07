package com.securelogin.server.account;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class TotpTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    @Test public void rfc6238AppendixBSha1AndWindow() throws Exception {
        byte[] secret="12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        long[] times={59,1111111109L,1111111111L,1234567890L,2000000000L,20000000000L};
        String[] expected={"287082","081804","050471","005924","279037","353130"};
        for (int i=0;i<times.length;i++) {
            long step=times[i]/30;
            assertEquals(expected[i],Totp.code(secret,step));
            assertEquals(step,Totp.match(secret,expected[i],times[i]+30,step-1));
            assertEquals(-1,Totp.match(secret,expected[i],times[i],step));
            assertEquals(-1,Totp.match(secret,expected[i],times[i]+60,step-1));
        }
    }
    @Test public void encryptedSeedsAreBoundToAccountAndKeySurvivesRestart() throws Exception {
        var dir=temp.getRoot().toPath();
        var id=UUID.randomUUID(); byte[] secret=Totp.random(20);
        var first=new Totp(dir,false);
        byte[] encrypted=first.encrypt(id,secret);
        assertFalse(java.util.Arrays.equals(encrypted,first.encrypt(id,secret)));
        var reopened=new Totp(dir,true);
        assertArrayEquals(secret,reopened.decrypt(id,encrypted));
        assertThrows(GeneralSecurityException.class,() -> reopened.decrypt(UUID.randomUUID(),encrypted));
        encrypted[12]^=1;
        assertThrows(GeneralSecurityException.class,() -> reopened.decrypt(id,encrypted));
        Files.delete(dir.resolve("totp-master.key"));
        assertThrows(GeneralSecurityException.class,() -> new Totp(dir,true));
    }
}
