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

    @Test public void kickRequiresExplicitBlockOptionAndPreservesTheOriginalPacketLayout() {
        UUID nonce = UUID.randomUUID();
        var request = Request.blockAndKick(nonce,2);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            // 1.0.19 sends an empty filter with the BLOCK action.
            buf.writeUUID(nonce); buf.writeVarInt(8); buf.writeInt(2); buf.writeUtf("",16);
            var old = AdminPackets.readRequest(buf);
            assertEquals(Action.BLOCK,old.action());
            assertFalse(old.kickAfterBlock());
            buf.clear();
            AdminPackets.writeRequest(request,buf);
            var decoded = AdminPackets.readRequest(buf);
            assertEquals(request,decoded);
            assertTrue(decoded.kickAfterBlock());
            assertFalse(new Request(nonce,Action.BLOCK,2,"kick").kickAfterBlock());
            assertFalse(new Request(nonce,Action.REVOKE,2,decoded.filter()).kickAfterBlock());
            assertFalse(new Request(nonce,Action.SEARCH,2,decoded.filter()).kickAfterBlock());
            buf.clear();
            AdminPackets.writeRequest(request,buf);
            buf.writeByte(1);
            assertThrows(IllegalArgumentException.class,() -> AdminPackets.readRequest(buf));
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
