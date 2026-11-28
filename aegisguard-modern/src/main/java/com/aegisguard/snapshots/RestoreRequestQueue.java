package com.aegisguard.snapshots;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * In-memory staff restore queue. No Bukkit types, so duplicate, expiry, and
 * decision rules can be tested without a server. One pending request per plot.
 */
public final class RestoreRequestQueue {

    public enum SubmitKind { QUEUED, REPLACED, DUPLICATE }
    public enum DecisionKind { APPLIED, NOT_FOUND, NOT_PENDING, EXPIRED, AMBIGUOUS }
    public enum FindKind { FOUND, NONE, AMBIGUOUS }

    public record SubmitResult(SubmitKind kind, RestoreRequest current, RestoreRequest replaced) {
        public static SubmitResult queued(RestoreRequest current) {
            return new SubmitResult(SubmitKind.QUEUED, current, null);
        }
        public static SubmitResult replaced(RestoreRequest current, RestoreRequest previous) {
            return new SubmitResult(SubmitKind.REPLACED, current, previous);
        }
        public static SubmitResult duplicate(RestoreRequest existing) {
            return new SubmitResult(SubmitKind.DUPLICATE, existing, null);
        }
    }

    public record Decision(DecisionKind kind, RestoreRequest request) {}

    public record Find(FindKind kind, RestoreRequest request) {
        public static Find found(RestoreRequest request) { return new Find(FindKind.FOUND, request); }
        public static Find none() { return new Find(FindKind.NONE, null); }
        public static Find ambiguous() { return new Find(FindKind.AMBIGUOUS, null); }
    }

    private final Map<UUID, RestoreRequest> byId = new LinkedHashMap<>();
    private final Map<UUID, UUID> pendingByPlot = new LinkedHashMap<>();

    public synchronized boolean isEmpty() {
        return byId.isEmpty();
    }

    public synchronized List<RestoreRequest> all() {
        return new ArrayList<>(byId.values());
    }

    public synchronized List<RestoreRequest> pending() {
        List<RestoreRequest> out = new ArrayList<>();
        for (RestoreRequest request : byId.values()) {
            if (request.pending()) out.add(request);
        }
        out.sort(Comparator.comparingLong(RestoreRequest::createdAt));
        return out;
    }

    public synchronized RestoreRequest pendingForPlot(UUID plotId) {
        if (plotId == null) return null;
        UUID id = pendingByPlot.get(plotId);
        if (id == null) return null;
        RestoreRequest request = byId.get(id);
        if (request == null || !request.pending()) {
            pendingByPlot.remove(plotId);
            return null;
        }
        return request;
    }

    /**
     * Files {@code incoming} as the plot's only pending request.
     * The same snapshot is a duplicate. A different snapshot supersedes the old ticket.
     */
    public synchronized SubmitResult submit(RestoreRequest incoming) {
        if (incoming == null || !incoming.pending()) {
            throw new IllegalArgumentException("only a new pending request can be submitted");
        }
        RestoreRequest existing = pendingForPlot(incoming.plotId());
        if (existing != null) {
            if (existing.snapshotId().equals(incoming.snapshotId())) {
                return SubmitResult.duplicate(existing);
            }
            existing.transition(RestoreRequest.Status.SUPERSEDED, incoming.createdAt(),
                    null, "", "replaced");
            pendingByPlot.remove(incoming.plotId());
            byId.put(incoming.id(), incoming);
            pendingByPlot.put(incoming.plotId(), incoming.id());
            return SubmitResult.replaced(incoming, existing);
        }
        byId.put(incoming.id(), incoming);
        pendingByPlot.put(incoming.plotId(), incoming.id());
        return SubmitResult.queued(incoming);
    }

    /** Marks due pending requests expired and returns them. Zero expiry never matches. */
    public synchronized List<RestoreRequest> expire(long now) {
        List<RestoreRequest> expired = new ArrayList<>();
        for (RestoreRequest request : new ArrayList<>(byId.values())) {
            if (!request.expiredAt(now)) continue;
            request.transition(RestoreRequest.Status.EXPIRED, now, null, "System", "expired");
            pendingByPlot.remove(request.plotId(), request.id());
            expired.add(request);
        }
        return expired;
    }

    public synchronized Find findPending(String token) {
        if (token == null || token.isBlank()) return Find.none();
        String needle = token.trim().toLowerCase(Locale.ROOT);
        List<RestoreRequest> hits = new ArrayList<>();
        for (RestoreRequest request : byId.values()) {
            if (!request.pending()) continue;
            String id = request.id().toString().toLowerCase(Locale.ROOT);
            if (id.equals(needle) || id.startsWith(needle)) hits.add(request);
        }
        if (hits.isEmpty()) return Find.none();
        if (hits.size() > 1) return Find.ambiguous();
        return Find.found(hits.get(0));
    }

    /**
     * Approves, denies, or withdraws a still-pending request.
     * A request that has already passed its expiry is expired instead of decided.
     */
    public synchronized Decision decide(UUID id, RestoreRequest.Status next, UUID actorId,
                                        String actorName, long now) {
        if (next != RestoreRequest.Status.APPROVED
                && next != RestoreRequest.Status.DENIED
                && next != RestoreRequest.Status.WITHDRAWN) {
            throw new IllegalArgumentException("decide only approves, denies, or withdraws");
        }
        RestoreRequest request = id == null ? null : byId.get(id);
        if (request == null) return new Decision(DecisionKind.NOT_FOUND, null);
        if (!request.pending()) return new Decision(DecisionKind.NOT_PENDING, request);
        if (request.expiredAt(now)) {
            request.transition(RestoreRequest.Status.EXPIRED, now, null, "System", "expired");
            pendingByPlot.remove(request.plotId(), request.id());
            return new Decision(DecisionKind.EXPIRED, request);
        }
        request.transition(next, now, actorId, actorName, next.name().toLowerCase(Locale.ROOT));
        pendingByPlot.remove(request.plotId(), request.id());
        return new Decision(DecisionKind.APPLIED, request);
    }

    public synchronized Decision withdraw(UUID plotId, UUID requesterId, long now) {
        RestoreRequest request = pendingForPlot(plotId);
        if (request == null) return new Decision(DecisionKind.NOT_FOUND, null);
        if (requesterId == null || !requesterId.equals(request.requesterId())) {
            return new Decision(DecisionKind.NOT_PENDING, request);
        }
        return decide(request.id(), RestoreRequest.Status.WITHDRAWN, requesterId,
                request.requesterName(), now);
    }

    /** Moves an approved ticket to failed after the restore itself does not apply. */
    public synchronized boolean markFailed(UUID id, long now, String note) {
        RestoreRequest request = id == null ? null : byId.get(id);
        if (request == null || request.status() != RestoreRequest.Status.APPROVED) return false;
        request.transition(RestoreRequest.Status.FAILED, now, request.decidedBy(),
                request.decidedByName(), note == null ? "failed" : note);
        return true;
    }

    /**
     * Loads disk rows under any requests already filed this session.
     * A session pending ticket wins the one-per-plot slot.
     */
    public synchronized void loadMerge(List<RestoreRequest> disk) {
        List<RestoreRequest> session = new ArrayList<>(byId.values());
        byId.clear();
        pendingByPlot.clear();
        if (disk != null) {
            for (RestoreRequest request : disk) {
                if (request != null) byId.put(request.id(), request);
            }
        }
        for (RestoreRequest request : session) {
            byId.put(request.id(), request);
        }
        reindexPending();
    }

    /** Drops old decided rows. Pending rows are never pruned. */
    public synchronized int pruneDecided(long now, long maxAgeMillis, int maxKept) {
        List<RestoreRequest> decided = new ArrayList<>();
        for (RestoreRequest request : byId.values()) {
            if (!request.pending()) decided.add(request);
        }
        decided.sort(Comparator.comparingLong(RestoreRequest::decidedAt));
        int removed = 0;
        if (maxAgeMillis > 0L) {
            long cutoff = now - maxAgeMillis;
            for (RestoreRequest request : new ArrayList<>(decided)) {
                long when = request.decidedAt() > 0L ? request.decidedAt() : request.createdAt();
                if (when >= cutoff) break;
                byId.remove(request.id());
                decided.remove(request);
                removed++;
            }
        }
        int cap = Math.max(0, maxKept);
        while (decided.size() > cap) {
            RestoreRequest oldest = decided.remove(0);
            byId.remove(oldest.id());
            removed++;
        }
        return removed;
    }

    private void reindexPending() {
        pendingByPlot.clear();
        List<RestoreRequest> pending = new ArrayList<>();
        for (RestoreRequest request : byId.values()) {
            if (request.pending()) pending.add(request);
        }
        pending.sort(Comparator.comparingLong(RestoreRequest::createdAt));
        for (RestoreRequest request : pending) {
            UUID previousId = pendingByPlot.put(request.plotId(), request.id());
            if (previousId != null && !previousId.equals(request.id())) {
                RestoreRequest previous = byId.get(previousId);
                if (previous != null && previous.pending()) {
                    previous.transition(RestoreRequest.Status.SUPERSEDED, request.createdAt(),
                            null, "", "duplicate pending on load");
                }
            }
        }
    }
}
