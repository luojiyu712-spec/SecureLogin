package com.securelogin.server.account;

import java.nio.file.*;
import java.util.Properties;
import java.util.Set;

record ManagementPolicy(int recoveryMinutes, int maximumTrustedDevices, int historyDays, int auditDays) {
    static ManagementPolicy load(Path directory) throws Exception {
        Path file = directory.resolve("management.properties");
        if (Files.notExists(file)) Files.writeString(file, "recoveryMinutes=10\nmaximumTrustedDevices=5\nhistoryDays=30\nauditDays=365\n", StandardOpenOption.CREATE_NEW);
        Properties p = new Properties();
        try (var reader=Files.newBufferedReader(file)) { p.load(reader); }
        if (!Set.of("recoveryMinutes","maximumTrustedDevices","historyDays","auditDays").containsAll(p.stringPropertyNames()))
            throw new IllegalArgumentException("Unknown management setting");
        return new ManagementPolicy(number(p,"recoveryMinutes",10,1,30),number(p,"maximumTrustedDevices",5,1,100),
                number(p,"historyDays",30,1,3650),number(p,"auditDays",365,1,3650));
    }
    private static int number(Properties p,String key,int fallback,int min,int max) {
        int n=Integer.parseInt(p.getProperty(key,Integer.toString(fallback)).strip());
        if(n<min || n>max) throw new IllegalArgumentException("Invalid " + key);
        return n;
    }
}
