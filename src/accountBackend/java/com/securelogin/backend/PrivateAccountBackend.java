package com.securelogin.backend;

import com.securelogin.internal.AccountBackend;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import org.sqlite.JDBC;

public final class PrivateAccountBackend implements AccountBackend {
    @Override
    public Connection connect(String url, Properties options) throws SQLException {
        return new JDBC().connect(url, options);
    }

    @Override
    public byte[] derivePassword(char[] password, byte[] salt, int memory, int iterations) {
        var parameters = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13).withMemoryAsKB(memory)
                .withIterations(iterations).withParallelism(1).withSalt(salt).build();
        var generator = new Argon2BytesGenerator();
        generator.init(parameters);
        byte[] result = new byte[32];
        generator.generateBytes(password, result);
        return result;
    }

    @Override
    public boolean verifySignature(byte[] key, int keyOffset, byte[] signature, byte[] message) {
        var point = Ed25519.validatePublicKeyFullExport(key, keyOffset);
        return point != null && Ed25519.verify(signature, 0, point, message, 0, message.length);
    }
}
