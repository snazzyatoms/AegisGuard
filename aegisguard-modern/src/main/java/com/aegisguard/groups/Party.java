package com.aegisguard.groups;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * General-purpose player party: leader, members, timed invites.
 *
 * <p>Modeled on the arena party's proven concurrency shape: member and invite
 * sets are concurrent because on Folia a command thread can mutate membership
 * while the sidebar tick or another player's command iterates it. Member order
 * is unspecified; leadership is tracked separately via {@link #leaderId}.
 */
public final class Party {

    /** Result of accepting an invite while holding this party's membership lock. */
    public enum JoinOutcome {
        JOINED,
        FULL,
        NO_INVITE
    }

    private final UUID partyId;
    private volatile UUID leaderId;
    private volatile String name;
    private volatile org.bukkit.Location rallyPoint;
    private volatile long rallyExpireAt;
    private volatile org.bukkit.Location pingPoint;
    private volatile long pingExpireAt;
    private final Set<UUID> members = ConcurrentHashMap.newKeySet();
    private final java.util.Map<UUID, Long> pendingInvites = new ConcurrentHashMap<>();

    public Party(UUID leaderId, String name) {
        this(leaderId, name, UUID.randomUUID());
    }

    /** Rehydrating constructor for persisted parties. */
    public Party(UUID leaderId, String name, UUID partyId) {
        this.partyId = partyId == null ? UUID.randomUUID() : partyId;
        this.leaderId = Objects.requireNonNull(leaderId, "leaderId");
        this.name = name;
        this.members.add(leaderId);
    }

    /**
     * Network mirror whose members are exactly {@code acceptedMembers}.
     * {@code leaderId} leads only when that id was accepted; otherwise the
     * first accepted member leads, in the collection's iteration order.
     */
    public static Party mirror(UUID partyId, UUID leaderId, String title, Collection<UUID> acceptedMembers) {
        Objects.requireNonNull(partyId, "partyId");
        List<UUID> accepted = new ArrayList<>();
        if (acceptedMembers != null) {
            for (UUID id : acceptedMembers) {
                if (id != null && !accepted.contains(id)) accepted.add(id);
            }
        }
        if (accepted.isEmpty()) {
            throw new IllegalArgumentException("acceptedMembers");
        }
        UUID leader = leaderId != null && accepted.contains(leaderId) ? leaderId : accepted.get(0);
        Party party = new Party(leader, title, partyId);
        for (UUID id : accepted) party.addMember(id);
        return party;
    }

    public UUID getPartyId() { return partyId; }
    public UUID getLeaderId() { return leaderId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public synchronized void setLeaderId(UUID leaderId) {
        if (leaderId != null && members.contains(leaderId)) {
            this.leaderId = leaderId;
        }
    }

    // ------------------------------------------------------------------
    // Rally point — leader plants it, members teleport in on their own call.

    public void rally(org.bukkit.Location location, long expireAt) {
        this.rallyPoint = location == null ? null : location.clone();
        this.rallyExpireAt = expireAt;
    }

    /** Live rally point, or null if none/expired (clears lazily). */
    public org.bukkit.Location rallyPoint() {
        if (rallyPoint == null) return null;
        if (System.currentTimeMillis() > rallyExpireAt) {
            rallyPoint = null;
            return null;
        }
        return rallyPoint.clone();
    }

    // ------------------------------------------------------------------
    // Ping — any member marks a spot; the whole party sees it on the tracker.

    public void ping(org.bukkit.Location location, long expireAt) {
        this.pingPoint = location == null ? null : location.clone();
        this.pingExpireAt = expireAt;
    }

    /** Live ping point, or null if none/expired (clears lazily). */
    public org.bukkit.Location pingPoint() {
        if (pingPoint == null) return null;
        if (System.currentTimeMillis() > pingExpireAt) {
            pingPoint = null;
            return null;
        }
        return pingPoint.clone();
    }

    public void clearPing() {
        this.pingPoint = null;
    }

    public Set<UUID> getMembers() { return Set.copyOf(members); }
    public int size() { return members.size(); }
    public boolean isEmpty() { return members.isEmpty(); }
    public boolean isMember(UUID id) { return id != null && members.contains(id); }
    public boolean isLeader(UUID id) { return id != null && id.equals(leaderId); }

    public synchronized boolean addMember(UUID id) {
        if (id == null) return false;
        pendingInvites.remove(id);
        return members.add(id);
    }

    /** Removes a member; leadership passes to an arbitrary remaining member. */
    public synchronized boolean removeMember(UUID id) {
        if (id == null) return false;
        pendingInvites.remove(id);
        boolean removed = members.remove(id);
        if (removed && id.equals(leaderId) && !members.isEmpty()) {
            leaderId = members.iterator().next();
        }
        return removed;
    }

    public void invite(UUID id, long expireAt) {
        if (id == null || members.contains(id)) return;
        pendingInvites.put(id, expireAt);
    }

    public boolean hasInvite(UUID id) {
        Long exp = id == null ? null : pendingInvites.get(id);
        if (exp == null) return false;
        if (System.currentTimeMillis() > exp) {
            pendingInvites.remove(id);
            return false;
        }
        return true;
    }

    /**
     * Claims the invite and a member slot in one critical section.
     * {@code maxSize} is the party's cap, including the leader.
     */
    public synchronized JoinOutcome acceptInvite(UUID id, int maxSize) {
        if (!hasInvite(id)) return JoinOutcome.NO_INVITE;
        if (members.size() >= maxSize) return JoinOutcome.FULL;
        addMember(id);
        return JoinOutcome.JOINED;
    }

    public void declineInvite(UUID id) {
        if (id != null) pendingInvites.remove(id);
    }

    public void purgeExpiredInvites() {
        long now = System.currentTimeMillis();
        pendingInvites.entrySet().removeIf(e -> e.getValue() < now);
    }
}
