package com.securelogin.server;
import com.securelogin.network.ApprovalProtocol.Choice;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class OnlineRequestsTest {
    private final OnlineRequests<Object> requests=new OnlineRequests<>();
    private final Object owner=new Object(), candidate=new Object();
    private final UUID account=UUID.randomUUID();
    private final AtomicBoolean live=new AtomicBoolean(true);

    private OnlineRequests.Request<Object> open(boolean replacement,long now) {
        return requests.open(candidate,owner,account,"local",replacement,now,15,60,live::get);
    }
    @Test public void onlyOriginalOwnerCanConsumeRequestOnce() {
        var r=open(false,1);
        requests.answer(candidate,r.id,Choice.ALLOW,2);
        requests.answer(owner,UUID.randomUUID(),Choice.BLOCK,3);
        assertNull(r.choice);
        requests.answer(owner,r.id,Choice.DENY,4);
        requests.answer(owner,r.id,Choice.ALLOW,5);
        assertEquals(Choice.DENY,r.choice);
    }
    @Test public void cancelledChatLinksCannotDecideALaterRequest() {
        var first = open(false, 1);
        assertTrue(requests.pending(owner, first.id, 2));
        assertFalse(requests.pending(candidate, first.id, 2));
        assertTrue(requests.cancel(first));
        var next = open(false, 61_000_000_001L);
        assertNotNull(next);
        assertFalse(requests.cancel(first));
        assertFalse(requests.answer(owner, first.id, Choice.ALLOW, 61_000_000_002L));
        assertTrue(requests.pending(owner, next.id, 61_000_000_002L));
        assertTrue(requests.answer(owner, next.id, Choice.DENY, 61_000_000_002L));
        assertFalse(requests.pending(owner, next.id, 61_000_000_002L));
    }

    @Test public void disconnectAndExpiryInvalidateDecisions() {
        var r=open(false,1);
        live.set(false);
        requests.answer(owner,r.id,Choice.ALLOW,2);
        assertNull(r.choice);
        var closed=new AtomicInteger();
        requests.sweep(3,p -> closed.incrementAndGet());
        assertEquals(1,closed.get());
        live.set(true);
        var next=open(false,61_000_000_001L);
        requests.answer(owner,next.id,Choice.ALLOW,next.deadline);
        assertNull(next.choice);
    }
    @Test public void replacementRequiresDifferentDecisionAndDeviceRequestsAreThrottled() {
        var r=open(false,1);
        requests.answer(owner,r.id,Choice.ALLOW,2);
        requests.sweep(3,p -> {});
        assertNull(open(false,4));
        var replacement=open(true,5);
        assertNotEquals(r.id,replacement.id);
        requests.answer(owner,r.id,Choice.ALLOW,6);
        requests.answer(owner,replacement.id,Choice.BLOCK,7);
        assertNull(replacement.choice);
        requests.answer(owner,replacement.id,Choice.ALLOW,8);
        assertEquals(Choice.ALLOW,replacement.choice);
    }
}
