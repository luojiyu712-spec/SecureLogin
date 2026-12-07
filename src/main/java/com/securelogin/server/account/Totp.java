package com.securelogin.server.account;

import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

final class Totp {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final SecretKeySpec master;
    Totp(Path directory, boolean existingSecrets) throws Exception {
        Path file = directory.resolve("totp-master.key");
        if (Files.notExists(file) && !existingSecrets) {
            byte[] bytes = random(32);
            Path staged = directory.resolve(".totp-" + UUID.randomUUID());
            try {
                PrivateHandoff.writePrivate(staged, Base64.getEncoder().encodeToString(bytes));
                try { Files.createLink(file, staged); } catch (FileAlreadyExistsException concurrent) { /* winner published */ }
            } finally { Arrays.fill(bytes,(byte)0); Files.deleteIfExists(staged); }
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file)>128) throw new GeneralSecurityException("TOTP key unavailable");
        byte[] key = Base64.getDecoder().decode(Files.readString(file).strip());
        if (key.length!=32) throw new GeneralSecurityException("Invalid TOTP key");
        master = new SecretKeySpec(key,"AES");
        Arrays.fill(key,(byte)0);
    }
    static byte[] random(int size) { byte[] value=new byte[size]; RANDOM.nextBytes(value); return value; }
    static String base32(byte[] raw) {
        StringBuilder out=new StringBuilder();
        int bits=0, buffer=0;
        for(byte b:raw) {
            buffer=(buffer<<8)|(b&255); bits+=8;
            while(bits>=5) { bits-=5; out.append("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".charAt((buffer>>>bits)&31)); }
        }
        if(bits>0) out.append("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".charAt((buffer<<(5-bits))&31));
        return out.toString();
    }
    byte[] encrypt(UUID account,byte[] secret) throws GeneralSecurityException {
        byte[] iv=random(12);
        Cipher cipher=cipher(account,Cipher.ENCRYPT_MODE,iv);
        byte[] encrypted=cipher.doFinal(secret);
        return ByteBuffer.allocate(iv.length+encrypted.length).put(iv).put(encrypted).array();
    }
    byte[] decrypt(UUID account,byte[] blob) throws GeneralSecurityException {
        if (blob==null || blob.length!=48) throw new GeneralSecurityException("Invalid encrypted TOTP secret");
        return cipher(account,Cipher.DECRYPT_MODE,Arrays.copyOf(blob,12)).doFinal(blob,12,blob.length-12);
    }
    private Cipher cipher(UUID account,int mode,byte[] iv) throws GeneralSecurityException {
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,master,new GCMParameterSpec(128,iv));
        cipher.updateAAD(ByteBuffer.allocate(16).putLong(account.getMostSignificantBits()).putLong(account.getLeastSignificantBits()).array());
        return cipher;
    }
    static String code(byte[] secret,long step) throws GeneralSecurityException {
        Mac mac=Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(secret,"HmacSHA1"));
        byte[] hash=mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
        int offset=hash[hash.length-1]&15;
        int value=ByteBuffer.wrap(hash,offset,4).getInt() & 0x7fffffff;
        return String.format(Locale.ROOT,"%06d",value%1_000_000);
    }
    static long match(byte[] secret,String input,long epochSeconds,long last) throws GeneralSecurityException {
        if(!input.matches("[0-9]{6}")) return -1;
        long current=epochSeconds/30;
        for(long step=current+1;step>=current-1;step--) {
            if(step>last && step>=0 && MessageDigest.isEqual(code(secret,step).getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    input.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) return step;
        }
        return -1;
    }
}
