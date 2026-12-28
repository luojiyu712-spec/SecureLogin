package com.securelogin.server;
import java.nio.file.*;
import java.util.Properties;
import java.io.IOException;

record ApprovalConfig(Policy policy, boolean allowSameDeviceTakeover, boolean enabled, int timeout, int cooldown) {
    enum Policy { DENY_NEW, REQUIRE_ONLINE_APPROVAL, ALLOW_AUTHENTICATED_REPLACE }
    static ApprovalConfig load(Path config) {
        Path file=config.resolve("approvals.properties");
        try {
            Files.createDirectories(config);
            if (Files.notExists(file)) Files.writeString(file, """
                    duplicateLoginPolicy=DENY_NEW
                    allowSameDeviceTakeover=true
                    allowOnlineApproval=true
                    approvalTimeoutSeconds=90
                    approvalCooldownSeconds=60
                    """, StandardOpenOption.CREATE_NEW);
            var p=new Properties();
            try(var reader=Files.newBufferedReader(file)) {p.load(reader);}
            if (!java.util.Set.of("duplicateLoginPolicy","allowSameDeviceTakeover","allowOnlineApproval",
                    "approvalTimeoutSeconds","approvalCooldownSeconds").containsAll(p.stringPropertyNames()))
                throw new IllegalArgumentException("Unknown approval setting");
            int timeout=Integer.parseInt(p.getProperty("approvalTimeoutSeconds","90"));
            int cooldown=Integer.parseInt(p.getProperty("approvalCooldownSeconds","60"));
            if(timeout<1 || timeout>180 || cooldown<1 || cooldown>3600)
                throw new IllegalArgumentException("Invalid approval settings");
            return new ApprovalConfig(Policy.valueOf(p.getProperty("duplicateLoginPolicy","DENY_NEW")),
                    flag(p,"allowSameDeviceTakeover"), flag(p,"allowOnlineApproval"), timeout, cooldown);
        } catch(IOException e) {throw new IllegalStateException("Cannot load approval settings",e);}
    }

    private static boolean flag(Properties settings, String name) {
        return switch (settings.getProperty(name, "true")) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Invalid approval setting: " + name);
        };
    }
}
