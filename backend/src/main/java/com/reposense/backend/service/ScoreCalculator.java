package com.reposense.backend.service;

import java.time.Duration;
import java.time.Instant;

/**
 * Ranks repositories by popularity and activity.
 *
 * <ul>
 *   <li>Popularity: log-scaled stars (weight 10) and forks (weight 5), so a repo with
 *       100k stars does not drown out everything else.</li>
 *   <li>Freshness: up to 10 points, decaying with a half-life of about 4 months since
 *       the last push, so abandoned projects sink.</li>
 * </ul>
 */
public final class ScoreCalculator {

    static final double STAR_WEIGHT = 10;
    static final double FORK_WEIGHT = 5;
    static final double FRESHNESS_WEIGHT = 10;
    static final double FRESHNESS_DECAY_DAYS = 180;

    private ScoreCalculator() {
    }

    public static double calculate(Integer stars, Integer forks, Instant pushedAt, Instant now) {
        double popularity =
                STAR_WEIGHT * Math.log10(nonNegative(stars) + 1)
                + FORK_WEIGHT * Math.log10(nonNegative(forks) + 1);

        double freshness = 0;
        if (pushedAt != null) {
            double daysSincePush = Math.max(0, Duration.between(pushedAt, now).toHours() / 24.0);
            freshness = FRESHNESS_WEIGHT * Math.exp(-daysSincePush / FRESHNESS_DECAY_DAYS);
        }

        return Math.round((popularity + freshness) * 100) / 100.0;
    }

    private static int nonNegative(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }
}
