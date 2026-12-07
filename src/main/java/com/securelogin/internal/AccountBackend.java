package com.securelogin.internal;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;

/** The types shared between the Forge module and its private library class loader. */
public interface AccountBackend {
    Connection connect(String url, Properties options) throws SQLException;

    byte[] derivePassword(char[] password, byte[] salt, int memory, int iterations);

    boolean verifySignature(byte[] key, int keyOffset, byte[] signature, byte[] message);
}
