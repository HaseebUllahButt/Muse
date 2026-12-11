package dev.player.ui;

/** Pure maths for the cover pager (spec 2.2, 2.3). No Android types, so it can be tested off-device. */
final class CoverMath {
    private CoverMath() {}

    /** One page of drag = 0.75 x cover size. */
    static final float PAGE = 0.75f;
    static final float RELEASE_VELOCITY_FACTOR = 0.0001f;
    static final float RELEASE_THRESHOLD = 0.2f;
    static final float SETTLE_BASE_S = 0.65f;
    static final float SETTLE_FLING_SHARE = 0.2f;
    static final float CATEGORY_THRESHOLD = 0.6f;
    static final float VERTICAL_COMMIT_DP_S = 500f;
    static final float VERTICAL_COMMIT_PROGRESS = 0.3f;

    /** Release rule: -1, 0 or +1 page; offset (pages) and velocity (px/s) both measured towards "next". */
    static int releaseStep(float offsetPages, float velocityPxPerS) {
        float projected = offsetPages + velocityPxPerS * RELEASE_VELOCITY_FACTOR;
        if (projected >= RELEASE_THRESHOLD) return 1;
        if (projected <= -RELEASE_THRESHOLD) return -1;
        return 0;
    }

    /** Settle time in ms: speed = remaining/0.65 s + 0.2 x |fling| (fling counts only if it goes the same way). */
    static long settleMs(float remainingPx, float flingPxPerS) {
        float d = Math.abs(remainingPx);
        if (d < 0.5f) return 0;
        boolean same = flingPxPerS != 0f && (flingPxPerS > 0f) == (remainingPx > 0f);
        float speed = d / SETTLE_BASE_S + (same ? SETTLE_FLING_SHARE * Math.abs(flingPxPerS) : 0f);
        return Math.round(d / speed * 1000f);
    }

    /** Factor applied to each finger move past the list ends: 1 - |overscroll| / coverSize. */
    static float resistance(float overPx, float coverPx) {
        if (coverPx <= 0f) return 0f;
        return Math.max(0f, 1f - Math.abs(overPx) / coverPx);
    }

    /** True if an end overscroll (in pages) is far enough to change category. */
    static boolean categoryCommit(float overPages) {
        return overPages > CATEGORY_THRESHOLD;
    }

    /** Rubber band for a vertical drag with no target, d = dy / coverSize; result in cover sizes. */
    static float rubberBand(float d) {
        float a = Math.min(Math.abs(d), 1f);
        return Math.signum(d) * (float) Math.sqrt(a * 0.3f) * 0.3f;
    }

    /** Rubber band spring-back time: max(350 ms, |offset| / 2 covers per second). */
    static long rubberReturnMs(float offsetCovers) {
        return Math.max(350L, Math.round(Math.abs(offsetCovers) / 2f * 1000f));
    }

    /**
     * Vertical release: +1 = commit down, -1 = commit up, 0 = cancel.
     * A fling of 500 dp/s or more commits in its own direction (if that side has a target and
     * the drag is not on the other side); otherwise progress beyond 0.3 commits.
     */
    static int verticalCommit(float progress, float velocityDpPerS, boolean hasDown, boolean hasUp) {
        if (Math.abs(velocityDpPerS) >= VERTICAL_COMMIT_DP_S) {
            int dir = velocityDpPerS > 0f ? 1 : -1;
            int side = progress > 0f ? 1 : progress < 0f ? -1 : 0;
            if (side != 0 && side != dir) return 0;
            return (dir > 0 ? hasDown : hasUp) ? dir : 0;
        }
        if (progress > VERTICAL_COMMIT_PROGRESS && hasDown) return 1;
        if (progress < -VERTICAL_COMMIT_PROGRESS && hasUp) return -1;
        return 0;
    }

    /** Cover alpha at page offset p: max(0, (1-|p|) - 0.05) / 0.95. */
    static float coverAlpha(float p) {
        float a = Math.abs(p);
        if (a >= 0.95f) return 0f;
        return ((1f - a) - 0.05f) / 0.95f;
    }

    /** Cover scale at page offset p: 1 - 0.25|p|. */
    static float coverScale(float p) {
        return 1f - 0.25f * Math.abs(p);
    }

    /** Text overlay alpha: full until |p| = 0.4, linear to 0 at 0.65. */
    static float overlayAlpha(float p) {
        float a = Math.abs(p);
        if (a <= 0.4f) return 1f;
        if (a >= 0.65f) return 0f;
        return (0.65f - a) / 0.25f;
    }

    /** Tilt back: 5 deg x |p|. */
    static float rotationX(float p) { return 5f * Math.abs(p); }

    /** Turn away: -10 deg x p. */
    static float rotationY(float p) { return -10f * p; }
}
