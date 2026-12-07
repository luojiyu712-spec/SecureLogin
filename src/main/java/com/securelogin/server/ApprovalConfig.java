package com.securelogin.server;
import java.nio.file.*;
import java.util.Properties;
import java.io.IOException;

record ApprovalConfig(Policy policy, boolean enabled,int timeout,int cooldown) {
    enum Policy { DENY_NEW, REQUIRE_ONLINE_APPROVAL, ALLOW_AUTHENTICATED_REPLACE }
    static ApprovalConfig load(Path config) {
        Path file=config.resolve("approvals.properties");
        try {
            Files.createDirectories(config);
            if (Files.notExists(file)) Files.writeString(file,"duplicateLoginPolicy=DENY_NEW\nallowOnlineApproval=true\napprovalTimeoutSeconds=90\napprovalCooldownSeconds=60\n",StandardOpenOption.CREATE_NEW);
            var p=new Properties();
            try(var reader=Files.newBufferedReader(file)) {p.load(reader);}
            if (!java.util.Set.of("duplicateLoginPolicy","allowOnlineApproval","approvalTimeoutSeconds","approvalCooldownSeconds").containsAll(p.stringPropertyNames()))
                throw new IllegalArgumentException("Unknown approval setting");
            int timeout=Integer.parseInt(p.getProperty("approvalTimeoutSeconds","90"));
            int cooldown=Integer.parseInt(p.getProperty("approvalCooldownSeconds","60"));
            String enabled=p.getProperty("allowOnlineApproval","true");
            if(timeout<1 || timeout>180 || cooldown<1 || cooldown>3600 || !java.util.List.of("true","false").contains(enabled))
                throw new IllegalArgumentException("Invalid approval settings");
            return new ApprovalConfig(Policy.valueOf(p.getProperty("duplicateLoginPolicy","DENY_NEW")),Boolean.parseBoolean(enabled),timeout,cooldown);
        } catch(IOException e) {throw new IllegalStateException("Cannot load approval settings",e);}
    }
}
