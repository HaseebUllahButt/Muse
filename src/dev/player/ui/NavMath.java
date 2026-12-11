package dev.player.ui;

/** Pure gesture maths shared by the nav card pager, swipe-up and page transitions (no Android types, so it can be unit tested). */
final class NavMath {
    private NavMath() {}

    /** Release threshold in pages (spec 2.2). */
    static final float RELEASE_THRESHOLD = 0.2f;
    /** Velocity (px/s) to pages factor (spec 2.2). */
    static final float VELOCITY_FACTOR = 0.0001f;
    /** Overscroll past the end that changes category, in pages (spec 2.2 / 2.6). */
    static final float CATEGORY_THRESHOLD = 0.6f;
    /** Settle time with no fling, in seconds (spec 2.2). */
    static final float SETTLE_SECONDS = 0.65f;
    /** Share of the fling speed added to the settle speed (spec 2.2). */
    static final float FLING_SHARE = 0.2f;
    /** Progress past which a drag-driven transition commits (spec 2.3 / 2.6 / 3.5). */
    static final float COMMIT_PROGRESS = 0.3f;
    /** Fling speed in dp/s that commits a drag-driven transition by itself. */
    static final float COMMIT_DP_PER_S = 500f;

    /** Page to land on (-1, 0, +1) from the fractional offset in pages and the velocity in px/s along the same axis. */
    static int releaseTarget(float offsetPages, float velocityPxPerSec) {
        float projected = offsetPages + velocityPxPerSec * VELOCITY_FACTOR;
        if (projected >= RELEASE_THRESHOLD) return 1;
        if (projected <= -RELEASE_THRESHOLD) return -1;
        return 0;
    }

    /** Settle duration in ms: distance / (distance / 0.65 s + 0.2 x |v| when the fling goes the same way). */
    static long settleMillis(float remainingPx, float velocityPxPerSec, boolean sameDirection) {
        float rem = Math.abs(remainingPx);
        if (rem < 0.5f) return 0;
        float speed = rem / SETTLE_SECONDS + (sameDirection ? FLING_SHARE * Math.abs(velocityPxPerSec) : 0f);
        return Math.round(rem / speed * 1000f);
    }

    /** Multiplier for a finger move while over-scrolled by overPages past the end: 1 - |over|. */
    static float resist(float overPages) {
        float f = 1f - Math.abs(overPages);
        return f < 0 ? 0 : f;
    }

    /** True when an end overscroll (in pages) is far enough to change category. */
    static boolean isCategoryChange(float overPages) {
        return Math.abs(overPages) > CATEGORY_THRESHOLD;
    }

    /** Commit rule: |v| >= 500 dp/s commits in the fling direction (positive = forward), else progress > 0.3. */
    static boolean commit(float progress, float velocityDpPerSec) {
        if (Math.abs(velocityDpPerSec) >= COMMIT_DP_PER_S) return velocityDpPerSec > 0;
        return progress > COMMIT_PROGRESS;
    }
}
