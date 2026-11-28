package com.aegisguard.gui;

/**
 * Shared GUI pagination math — one clamped convention for the ~17 sites that
 * used to recompute {@code Math.max(0, ceil(size/perPage)-1)} plus a clamp.
 */
public record Pager(int totalItems, int perPage, int page, int maxPage) {

    /** Clamp {@code requestedPage} into [0, maxPage] for a list of {@code totalItems}. */
    public static Pager of(int totalItems, int perPage, int requestedPage) {
        int per = Math.max(1, perPage);
        int max = Math.max(0, (int) Math.ceil(totalItems / (double) per) - 1);
        int p = Math.max(0, Math.min(requestedPage, max));
        return new Pager(totalItems, per, p, max);
    }

    /** Max page index for {@code totalItems} items — replaces the inline ceil idiom. */
    public static int maxPage(int totalItems, int perPage) {
        return Math.max(0, (int) Math.ceil(totalItems / (double) Math.max(1, perPage)) - 1);
    }

    /** Clamp a requested page into [0, {@link #maxPage}]. */
    public static int clampPage(int totalItems, int perPage, int requestedPage) {
        return Math.max(0, Math.min(requestedPage, maxPage(totalItems, perPage)));
    }

    /** First item index on this page — feed a for-loop over the item list. */
    public int startIndex() {
        return page * perPage;
    }

    public boolean hasPrev() {
        return page > 0;
    }

    public boolean hasNext() {
        return page < maxPage;
    }
}
