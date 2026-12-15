package com.reposense.backend.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ScoreCalculatorTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void emptyRepositoryScoresZero() {
        assertThat(ScoreCalculator.calculate(null, null, null, NOW)).isZero();
        assertThat(ScoreCalculator.calculate(0, 0, null, NOW)).isZero();
    }

    @Test
    void moreStarsScoreHigherButLogarithmically() {
        double small = ScoreCalculator.calculate(9, 0, null, NOW);       // log10(10)  = 1
        double large = ScoreCalculator.calculate(99_999, 0, null, NOW);  // log10(1e5) = 5

        assertThat(small).isEqualTo(10.0);
        assertThat(large).isEqualTo(50.0);
    }

    @Test
    void recentlyPushedRepositoryBeatsAbandonedOneWithSameStars() {
        double active = ScoreCalculator.calculate(1000, 100, NOW.minus(Duration.ofDays(1)), NOW);
        double abandoned = ScoreCalculator.calculate(1000, 100, NOW.minus(Duration.ofDays(1500)), NOW);

        assertThat(active).isGreaterThan(abandoned);
        assertThat(active - abandoned).isLessThanOrEqualTo(ScoreCalculator.FRESHNESS_WEIGHT);
    }

    @Test
    void languageDoesNotAffectScore() {
        // The old formula added +1000 to every Java repository.
        double score = ScoreCalculator.calculate(10, 0, null, NOW);
        assertThat(score).isLessThan(20);
    }

    @Test
    void negativeValuesAreTreatedAsZero() {
        assertThat(ScoreCalculator.calculate(-5, -5, null, NOW)).isZero();
    }
}
