package com.securelogin.server;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public class AdmissionGateTest {
    private final AdmissionGate<String> gate = new AdmissionGate<>();
    private final AdmissionGate.Identity player = identity("GatePlayer");
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

    private static AdmissionGate.Identity identity(String name) {
        return new AdmissionGate.Identity(name, UUID.randomUUID());
    }

    private void verify(String connection, AdmissionGate.Identity id) {
        var barrier = gate.open(connection, id, "local", 0, 0);
        assertNotNull(barrier);
        var query = gate.poll(connection, 0);
        assertEquals(AdmissionGate.Response.VERIFY, gate.reply(connection, query, true, 1));
        assertFalse(barrier.isDone());
        assertTrue(gate.verified(connection, 2));
        assertTrue(barrier.isDone());
    }

    @Test public void openingAndSubmittingNeverGrantAdmission() {
        assertFalse(gate.admit("new", player, false, 0));
        gate.open("new", player, "local", 0, 0);
        assertFalse(gate.verified("new", 0));
        assertFalse(gate.admit("new", player, false, 0));
        var query = gate.poll("new", 0);
        assertEquals(AdmissionGate.Response.VERIFY, gate.reply("new", query, true, 1));
        assertFalse(gate.admit("new", player, false, 1));
    }

    @Test public void signOutSnapshotExcludesCurrentConnectionAndOtherProfiles() {
        verify("owner", player);
        assertTrue(gate.admit("owner", player, false, 3));
        gate.placed("owner");
        verify("reserved", player);
        assertTrue(gate.admit("reserved", player, false, 4, "owner"));
        assertNotNull(gate.open("prompt", player, "local", 5, 5));
        assertNotNull(gate.open("sameName", identity(player.name()), "local", 5, 5));
        assertNotNull(gate.open("sameId", new AdmissionGate.Identity("Other",player.uuid()), "local", 5, 5));
        var others = gate.otherConnections(player, "owner");
        assertEquals(java.util.Set.of("prompt", "reserved"), java.util.Set.copyOf(others));
        others.forEach(gate::close);
        assertTrue(gate.otherConnections(player, "owner").isEmpty());
        assertTrue(gate.waiting("sameName"));
        assertTrue(gate.waiting("sameId"));
        verify("fresh", player);
        assertTrue(gate.admit("fresh", player, false, 8, "owner"));
    }

    @Test public void completedForgeBarrierAloneCannotAuthorize() {
        var barrier = gate.open("a", player, "local", 0, 0);
        barrier.completeExceptionally(new IllegalStateException("other negotiation work failed"));
        assertTrue(barrier.isDone());
        assertFalse(gate.admit("a", player, false, 1));
        assertFalse(gate.reservedFor("a", player));
    }

    @Test public void challengeIsSingleUseAndConnectionBound() {
        gate.open("a", player, "local", 0, 0);
        gate.open("b", player, "local", 0, 0);
        var a = gate.poll("a", 0);
        var b = gate.poll("b", 0);
        assertNotEquals(a, b);
        assertEquals(AdmissionGate.Response.REJECT, gate.reply("b", a, true, 1));
        assertEquals(AdmissionGate.Response.WAIT, gate.reply("a", a, false, 1));
        assertEquals(AdmissionGate.Response.REJECT, gate.reply("a", a, true, 2));
    }

    @Test public void oneOutstandingPollAndWaitingHasAnAbsoluteLimit() {
        var barrier = gate.open("a", player, "local", 0, 0);
        var first = gate.poll("a", 0);
        assertNull(gate.poll("a", 10 * SECOND));
        assertEquals(AdmissionGate.Response.WAIT, gate.reply("a", first, false, 11 * SECOND));
        var second = gate.poll("a", 11 * SECOND);
        assertNotEquals(first.index(), second.index());
        assertEquals(AdmissionGate.Response.REJECT, gate.reply("a", second, true, AdmissionGate.LIFETIME));
        assertTrue(gate.expire("a", AdmissionGate.LIFETIME));
        assertTrue(barrier.isDone());
        assertFalse(gate.admit("a", player, false, AdmissionGate.LIFETIME));
    }

    @Test public void acceptanceRechecksIdentityDeadlineAndOnlinePlayers() {
        verify("a", player);
        assertFalse(gate.admit("a", identity(player.name()), false, 3));
        assertFalse(gate.admit("a", player, true, 3));
        assertFalse(gate.admit("a", player, false, AdmissionGate.LIFETIME));
    }

    @Test public void nativeChecksCanReleaseUnplacedReservation() {
        verify("a", player);
        assertTrue(gate.admit("a", player, false, 3));
        assertFalse(gate.admit("a", player, false, 3));
        gate.close("a");
        verify("b", player);
        assertTrue(gate.admit("b", player, false, 3));
        assertTrue(gate.reservedFor("b", player));
        assertFalse(gate.reservedFor("a", player));
        assertFalse(gate.reservedFor("b", identity(player.name())));
        gate.placed("b");
        assertFalse(gate.reservedFor("b", player));
        gate.close("a");
        verify("c", player);
        assertFalse(gate.admit("c", player, false, 4));
    }

    @Test public void caseAndUuidAliasesCannotReplaceOwner() {
        verify("a", player);
        assertTrue(gate.admit("a", player, false, 3));
        var differentUuid = identity("gAtEpLaYeR");
        verify("b", differentUuid);
        assertFalse(gate.admit("b", differentUuid, false, 3));
        var differentName = new AdmissionGate.Identity("SecondName", player.uuid());
        verify("c", differentName);
        assertFalse(gate.admit("c", differentName, false, 3));
    }

    @Test public void lateVerificationCannotResurrectClosedConnection() {
        var barrier = gate.open("a", player, "local", 0, 0);
        var query = gate.poll("a", 0);
        gate.reply("a", query, true, 0);
        gate.close("a");
        assertTrue(barrier.isDone());
        assertFalse(gate.verified("a", 1));
        assertFalse(gate.admit("a", player, false, 1));
    }

    @Test public void atomicReservationAdmitsOneRacingConnection() throws Exception {
        verify("a", player);
        verify("b", player);
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var a = pool.submit(() -> { start.await(); return gate.admit("a", player, false, 3); });
            var b = pool.submit(() -> { start.await(); return gate.admit("b", player, false, 3); });
            start.countDown();
            assertNotEquals(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
        } finally { pool.shutdownNow(); }
    }

    @Test public void limitsAreIndependentAndReleased() {
        for (int i = 0; i < 3; i++) assertNotNull(gate.open("a"+i, player, "ip", 0, 0));
        assertNull(gate.open("full", identity("gateplayer"), "otherIp", 0, 0));
        for (int i = 0; i < 2; i++) assertNotNull(gate.open("b"+i, identity("b"+i), "ip", 0, 0));
        assertNull(gate.open("full", identity("other"), "ip", 0, 0));
        gate.close("a0");
        assertNotNull(gate.open("again", player, "ip", 0, 0));
        gate.clear();
        for (int i = 0; i < 100; i++) assertNotNull(gate.open("c"+i, identity("p"+i), "ip"+i, 0, 0));
        assertNull(gate.open("full", player, "local", 0, 0));
        gate.clear();
        assertNotNull(gate.open("fresh", player, "local", 0, 0));
    }

    @Test public void interactiveDeviceStepKeepsOriginalDeadlineAndCannotReusePasswordQuery() {
        var barrier = gate.open("a", player, "ip", 0, 0);
        var password = gate.poll("a", 1);
        assertEquals(AdmissionGate.Response.VERIFY, gate.reply("a", password, true, 2));
        assertTrue(gate.nextStep("a", 3));
        assertFalse(barrier.isDone());
        var recovery = gate.poll("a", 4);
        assertNotEquals(password, recovery);
        assertEquals(AdmissionGate.Response.REJECT, gate.reply("a", password, true, 5));
        assertEquals(AdmissionGate.Response.VERIFY, gate.reply("a", recovery, true, 6));
        assertFalse(gate.verified("a", AdmissionGate.LIFETIME));
        assertTrue(gate.expire("a", AdmissionGate.LIFETIME));
        assertFalse(gate.admit("a", player, false, AdmissionGate.LIFETIME));
    }

    @Test public void replacementCanOnlyPassTheExactOnlineLease() {
        verify("original",player);
        assertTrue(gate.admit("original",player,false,3));
        gate.placed("original");
        verify("candidate",player);
        assertFalse(gate.admit("candidate",player,false,4,"another"));
        assertTrue(gate.admit("candidate",player,false,4,"original"));
        gate.close("original");
        assertTrue(gate.reservedFor("candidate",player));
    }

    @Test public void negotiationIncludesTimeAlreadySpentInLogin() {
        assertNull(gate.open("a", player, "local", 0, AdmissionGate.LIFETIME));
        assertNotNull(gate.open("b", player, "local", 0, AdmissionGate.LIFETIME - 1));
        assertTrue(gate.expire("b", AdmissionGate.LIFETIME));
    }

    @Test public void replacementCannotTargetAnUnplacedOrClosedSession() {
        verify("old", player);
        assertTrue(gate.admit("old", player, false, 3));
        verify("retry", player);
        assertFalse(gate.admit("retry", player, false, 4, "old"));
        gate.placed("old");
        gate.close("old");
        assertFalse(gate.admit("retry", player, false, 5, "old"));
        assertFalse(gate.reservedFor("retry", player));
    }

    @Test public void competingReconnectionsCannotReplaceThePendingWinnerOrItsSuccessor() {
        verify("old", player);
        assertTrue(gate.admit("old", player, false, 3));
        gate.placed("old");
        verify("first", player);
        verify("second", player);
        assertTrue(gate.admit("first", player, false, 4, "old"));
        assertFalse(gate.admit("second", player, false, 5, "old"));
        gate.close("old");
        assertTrue(gate.reservedFor("first", player));
        gate.placed("first");
        assertFalse(gate.admit("second", player, false, 6, "old"));
        assertEquals(1, gate.counts().reservedOrOnline());
    }
}
