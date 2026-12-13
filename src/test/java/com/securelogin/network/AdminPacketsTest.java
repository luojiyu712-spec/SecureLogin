package com.securelogin.network;

import com.securelogin.network.AdminPanel.*;
import io.netty.buffer.Unpooled;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;
import static org.junit.Assert.*;

public class AdminPacketsTest {
    private static final Query DIRECTORY = new Query("Al",1,"",0);
    private static final Entry ENTRY = new Entry(123,"ADMIN_BLOCKED","OP/"+UUID.randomUUID(),UUID.randomUUID().toString());

    private static View roundTrip(View original) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            AdminPackets.write(original,buf);
            return AdminPackets.read(buf);
        } finally {
            buf.release();
        }
    }

    @Test public void profilesAndReportsKeepTheirContext() {
        var profile = new Profile(UUID.randomUUID(),UUID.randomUUID(),true,"ACTIVE",2,true);
        var page = new Page(profile,List.of(new Row(UUID.randomUUID(),"工作站","TRUSTED")),true);
        var query = new Query("Al",1,"Alex",2);
        var audit = new Audit("Alex",Collections.nCopies(AdminPanel.AUDIT_LIMIT,ENTRY));
        for (var view : List.of(
                new View(UUID.randomUUID(),AdminPanel.OPEN,DIRECTORY,Page.EMPTY,"",null),
                new View(UUID.randomUUID(),UUID.randomUUID(),query,page,"",audit),
                new View(UUID.randomUUID(),UUID.randomUUID(),DIRECTORY,Page.EMPTY,"",new Sessions(2,10,9,1,List.of("Alex"))),
                new View(UUID.randomUUID(),UUID.randomUUID(),query,page,"",
                        new Handoff("Alex","config/securelogin/private-recovery/"+UUID.randomUUID()+".txt")))) {
            assertEquals(view,roundTrip(view));
        }
    }

    @Test public void rejectsOversizeAuditAndImpossibleSessionPages() {
        var audit = new Audit("Alex",Collections.nCopies(AdminPanel.AUDIT_LIMIT+1,ENTRY));
        for (Report report : List.of(audit,new Sessions(0,1,1,1,List.of("Alex")))) {
            var view = new View(UUID.randomUUID(),UUID.randomUUID(),DIRECTORY,Page.EMPTY,"",report);
            assertThrows(IllegalArgumentException.class,() -> roundTrip(view));
        }
    }
}
