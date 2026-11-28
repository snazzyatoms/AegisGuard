package com.aegisguard.snapshots;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestoreRequestQueueTest {

    @Test
    void onePendingRequestPerPlotAndSameSnapshotIsADuplicate() {
        RestoreRequestQueue queue = new RestoreRequestQueue();
        UUID plot = UUID.randomUUID();
        UUID snap = UUID.randomUUID();
        RestoreRequest first = request(plot, snap, 1_000L);
        assertEquals(RestoreRequestQueue.SubmitKind.QUEUED, queue.submit(first).kind());

        RestoreRequestQueue.SubmitResult again = queue.submit(request(plot, snap, 2_000L));
        assertEquals(RestoreRequestQueue.SubmitKind.DUPLICATE, again.kind());
        assertEquals(first.id(), again.current().id());
        assertEquals(1, queue.pending().size());
    }

    @Test
    void aDifferentSnapshotReplacesThePendingRequest() {
        RestoreRequestQueue queue = new RestoreRequestQueue();
        UUID plot = UUID.randomUUID();
        RestoreRequest first = request(plot, UUID.randomUUID(), 1_000L);
        queue.submit(first);
        RestoreRequest second = request(plot, UUID.randomUUID(), 2_000L);
        RestoreRequestQueue.SubmitResult replaced = queue.submit(second);

        assertEquals(RestoreRequestQueue.SubmitKind.REPLACED, replaced.kind());
        assertEquals(RestoreRequest.Status.SUPERSEDED, first.status());
        assertEquals(second.id(), queue.pendingForPlot(plot).id());
        assertEquals(1, queue.pending().size());
    }

    @Test
    void expirySkipsOpenEndedRequestsAndFreesThePlot() {
        RestoreRequestQueue queue = new RestoreRequestQueue();
        UUID lasting = UUID.randomUUID();
        UUID dying = UUID.randomUUID();
        queue.submit(request(lasting, UUID.randomUUID(), 1_000L, 0L));
        RestoreRequest finite = request(dying, UUID.randomUUID(), 1_000L, 5_000L);
        queue.submit(finite);

        assertTrue(queue.expire(4_999L).isEmpty());
        List<RestoreRequest> expired = queue.expire(5_000L);
        assertEquals(List.of(finite.id()), expired.stream().map(RestoreRequest::id).toList());
        assertEquals(RestoreRequest.Status.EXPIRED, finite.status());
        assertNull(queue.pendingForPlot(dying));
        assertEquals(lasting, queue.pending().get(0).plotId());
    }

    @Test
    void approveDenyAndWithdrawOnlyApplyToPendingTickets() {
        RestoreRequestQueue queue = new RestoreRequestQueue();
        UUID actor = UUID.randomUUID();
        RestoreRequest request = request(UUID.randomUUID(), UUID.randomUUID(), 1_000L);
        queue.submit(request);

        RestoreRequestQueue.Decision approved = queue.decide(request.id(),
                RestoreRequest.Status.APPROVED, actor, "Mod", 2_000L);
        assertEquals(RestoreRequestQueue.DecisionKind.APPLIED, approved.kind());
        assertEquals(RestoreRequestQueue.DecisionKind.NOT_PENDING,
                queue.decide(request.id(), RestoreRequest.Status.DENIED, actor, "Mod", 3_000L).kind());
        assertTrue(queue.markFailed(request.id(), 4_000L, "restore failed"));
        assertEquals(RestoreRequest.Status.FAILED, request.status());

        RestoreRequest other = request(UUID.randomUUID(), UUID.randomUUID(), 1_000L);
        queue.submit(other);
        assertEquals(RestoreRequestQueue.DecisionKind.APPLIED,
                queue.withdraw(other.plotId(), other.requesterId(), 2_000L).kind());
        assertEquals(RestoreRequest.Status.WITHDRAWN, other.status());
        assertEquals(RestoreRequestQueue.DecisionKind.NOT_FOUND,
                queue.withdraw(other.plotId(), UUID.randomUUID(), 3_000L).kind());
    }

    @Test
    void decidingAStaleTicketExpiresItInstead() {
        RestoreRequestQueue queue = new RestoreRequestQueue();
        RestoreRequest request = request(UUID.randomUUID(), UUID.randomUUID(), 1_000L, 1_500L);
        queue.submit(request);
        RestoreRequestQueue.Decision decision = queue.decide(request.id(),
                RestoreRequest.Status.APPROVED, UUID.randomUUID(), "Mod", 1_500L);
        assertEquals(RestoreRequestQueue.DecisionKind.EXPIRED, decision.kind());
        assertEquals(RestoreRequest.Status.EXPIRED, request.status());
        assertTrue(queue.pending().isEmpty());
    }

    @Test
    void prefixLookupIsUniqueAmongPendingTickets() {
        RestoreRequestQueue queue = new RestoreRequestQueue();
        RestoreRequest request = request(UUID.randomUUID(), UUID.randomUUID(), 1_000L);
        queue.submit(request);
        assertEquals(RestoreRequestQueue.FindKind.FOUND,
                queue.findPending(request.shortId()).kind());
        assertEquals(RestoreRequestQueue.FindKind.NONE, queue.findPending("zzzzzzzz").kind());
    }

    @Test
    void codecRoundTripAndLoadKeepsSessionPending() {
        RestoreRequest original = request(UUID.randomUUID(), UUID.randomUUID(), 4_000L, 9_000L);
        original.recordCharge(12.5D);
        RestoreRequest loaded = RestoreRequest.fromMap(original.id(), original.toMap());
        assertEquals(original.id(), loaded.id());
        assertEquals(original.plotId(), loaded.plotId());
        assertEquals(original.snapshotId(), loaded.snapshotId());
        assertEquals(12.5D, loaded.costCharged());
        assertEquals(RestoreRequest.Status.PENDING, loaded.status());

        RestoreRequestQueue queue = new RestoreRequestQueue();
        RestoreRequest session = request(original.plotId(), UUID.randomUUID(), 8_000L);
        queue.submit(session);
        queue.loadMerge(List.of(loaded));
        assertEquals(session.id(), queue.pendingForPlot(original.plotId()).id());
        assertEquals(RestoreRequest.Status.SUPERSEDED,
                queue.all().stream().filter(item -> item.id().equals(original.id())).findFirst().orElseThrow().status());
    }

    @Test
    void pruneDropsOldDecisionsAndKeepsPending() {
        RestoreRequestQueue queue = new RestoreRequestQueue();
        RestoreRequest pending = request(UUID.randomUUID(), UUID.randomUUID(), 1_000L);
        queue.submit(pending);
        RestoreRequest decided = request(UUID.randomUUID(), UUID.randomUUID(), 1_000L);
        queue.submit(decided);
        queue.decide(decided.id(), RestoreRequest.Status.DENIED, UUID.randomUUID(), "Mod", 2_000L);
        assertEquals(1, queue.pruneDecided(2_000L + 86_400_000L, 1_000L, 10));
        assertEquals(List.of(pending.id()), queue.all().stream().map(RestoreRequest::id).toList());
    }

    private static RestoreRequest request(UUID plot, UUID snapshot, long created) {
        return request(plot, snapshot, created, 0L);
    }

    private static RestoreRequest request(UUID plot, UUID snapshot, long created, long expiresAt) {
        return new RestoreRequest(UUID.randomUUID(), plot, snapshot, UUID.randomUUID(), "Ada",
                "Home", created, created, expiresAt, 0.0D);
    }

    @Test
    void mapOmitsNothingTheLoaderRequires() {
        RestoreRequest request = request(UUID.randomUUID(), UUID.randomUUID(), 3L);
        Map<String, Object> map = request.toMap();
        assertTrue(map.containsKey("plotId"));
        assertTrue(map.containsKey("snapshotId"));
        assertTrue(map.containsKey("requesterId"));
        assertEquals("PENDING", map.get("status"));
    }
}
