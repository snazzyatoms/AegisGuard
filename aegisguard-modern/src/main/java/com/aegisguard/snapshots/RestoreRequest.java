package com.aegisguard.snapshots;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * One owner restore ticket filed while {@code self_backup.restore_mode} is {@code staff}.
 * Pending tickets are the queue; decided tickets stay only so a restart can show
 * what already happened and so a crash cannot replay an approval.
 */
public final class RestoreRequest {

    public enum Status {
        PENDING,
        APPROVED,
        DENIED,
        EXPIRED,
        WITHDRAWN,
        SUPERSEDED,
        FAILED
    }

    private final UUID id;
    private final UUID plotId;
    private final UUID snapshotId;
    private final UUID requesterId;
    private final String requesterName;
    private final String plotName;
    private final long snapshotTimestamp;
    private final long createdAt;
    private final long expiresAt;
    /** Vault held for this ticket. Stays 0 until the fee is withdrawn, then 0 again once that hold is refunded. */
    private double costCharged;
    private Status status;
    private UUID decidedBy;
    private String decidedByName;
    private long decidedAt;
    private String note;

    public RestoreRequest(UUID id, UUID plotId, UUID snapshotId, UUID requesterId, String requesterName,
                          String plotName, long snapshotTimestamp, long createdAt, long expiresAt,
                          double costCharged) {
        this(id, plotId, snapshotId, requesterId, requesterName, plotName, snapshotTimestamp,
                createdAt, expiresAt, costCharged, Status.PENDING, null, "", 0L, "");
    }

    public RestoreRequest(UUID id, UUID plotId, UUID snapshotId, UUID requesterId, String requesterName,
                          String plotName, long snapshotTimestamp, long createdAt, long expiresAt,
                          double costCharged, Status status, UUID decidedBy, String decidedByName,
                          long decidedAt, String note) {
        this.id = id;
        this.plotId = plotId;
        this.snapshotId = snapshotId;
        this.requesterId = requesterId;
        this.requesterName = requesterName == null ? "" : requesterName;
        this.plotName = plotName == null || plotName.isBlank() ? "plot" : plotName;
        this.snapshotTimestamp = snapshotTimestamp;
        this.createdAt = createdAt;
        this.expiresAt = Math.max(0L, expiresAt);
        this.costCharged = Math.max(0.0D, costCharged);
        this.status = status == null ? Status.PENDING : status;
        this.decidedBy = decidedBy;
        this.decidedByName = decidedByName == null ? "" : decidedByName;
        this.decidedAt = decidedAt;
        this.note = note == null ? "" : note;
    }

    public UUID id() { return id; }
    public UUID plotId() { return plotId; }
    public UUID snapshotId() { return snapshotId; }
    public UUID requesterId() { return requesterId; }
    public String requesterName() { return requesterName; }
    public String plotName() { return plotName; }
    public long snapshotTimestamp() { return snapshotTimestamp; }
    public long createdAt() { return createdAt; }
    public long expiresAt() { return expiresAt; }
    public double costCharged() { return costCharged; }

    /** Records the fee withdrawn for this ticket, or {@code 0} once that hold has been released. */
    public void recordCharge(double amount) {
        this.costCharged = Math.max(0.0D, amount);
    }
    public Status status() { return status; }
    public UUID decidedBy() { return decidedBy; }
    public String decidedByName() { return decidedByName; }
    public long decidedAt() { return decidedAt; }
    public String note() { return note; }

    public boolean pending() { return status == Status.PENDING; }

    /** True when {@code now} is at or past a configured expiry. {@code expiresAt <= 0} never expires. */
    public boolean expiredAt(long now) {
        return pending() && expiresAt > 0L && expiresAt <= now;
    }

    public String shortId() {
        String text = id.toString();
        return text.length() > 8 ? text.substring(0, 8) : text;
    }

    void transition(Status next, long when, UUID actorId, String actorName, String decisionNote) {
        this.status = next;
        this.decidedAt = when;
        this.decidedBy = actorId;
        this.decidedByName = actorName == null ? "" : actorName;
        if (decisionNote != null) this.note = decisionNote;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("plotId", plotId.toString());
        map.put("snapshotId", snapshotId.toString());
        map.put("requesterId", requesterId.toString());
        map.put("requesterName", requesterName);
        map.put("plotName", plotName);
        map.put("snapshotTimestamp", snapshotTimestamp);
        map.put("createdAt", createdAt);
        map.put("expiresAt", expiresAt);
        map.put("cost", costCharged);
        map.put("status", status.name());
        map.put("decidedBy", decidedBy == null ? "" : decidedBy.toString());
        map.put("decidedByName", decidedByName);
        map.put("decidedAt", decidedAt);
        map.put("note", note);
        return map;
    }

    public static RestoreRequest fromMap(UUID id, Map<String, Object> map) {
        if (id == null || map == null) return null;
        UUID plotId = uuid(map.get("plotId"));
        UUID snapshotId = uuid(map.get("snapshotId"));
        UUID requesterId = uuid(map.get("requesterId"));
        if (plotId == null || snapshotId == null || requesterId == null) return null;
        Status status;
        try {
            status = Status.valueOf(String.valueOf(map.getOrDefault("status", "PENDING"))
                    .trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
        return new RestoreRequest(
                id,
                plotId,
                snapshotId,
                requesterId,
                text(map.get("requesterName")),
                text(map.get("plotName")),
                number(map.get("snapshotTimestamp")),
                number(map.get("createdAt")),
                number(map.get("expiresAt")),
                map.get("cost") instanceof Number cost ? cost.doubleValue() : 0.0D,
                status,
                uuid(map.get("decidedBy")),
                text(map.get("decidedByName")),
                number(map.get("decidedAt")),
                text(map.get("note")));
    }

    private static UUID uuid(Object raw) {
        if (raw == null) return null;
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) return null;
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static long number(Object raw) {
        return raw instanceof Number number ? number.longValue() : 0L;
    }

    private static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw);
    }
}
