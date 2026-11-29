package io.utm.uss.planning;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class WeatherAssessorTest {

    private static final Instant H10 = Instant.parse("2026-10-05T10:00:00Z");
    private static final WeatherLimits L = WeatherLimits.DEFAULT;

    private static WeatherSnapshot calm(Instant hour) {
        return new WeatherSnapshot(hour, 3, 5, 0, 10_000);
    }

    @Test
    void calmWeatherIsGo() {
        var a = WeatherAssessor.assess(List.of(calm(H10)), L, H10.plusSeconds(600), H10.plusSeconds(1200));
        assertTrue(a.isGo());
    }

    @Test
    void reportsEachBreachedLimit() {
        var bad = new WeatherSnapshot(H10, 11, 15, 2.0, 400);
        var a = WeatherAssessor.assess(List.of(bad), L, H10, H10.plusSeconds(600));
        assertTrue(a.covered());
        assertEquals(4, a.violations().size());
        assertFalse(a.isGo());
    }

    @Test
    void onlyHoursOverlappingTheFlightCount() {
        var windyLater = new WeatherSnapshot(H10.plusSeconds(7200), 20, 25, 0, 10_000);
        var a = WeatherAssessor.assess(List.of(calm(H10), windyLater), L, H10, H10.plusSeconds(1800));
        assertTrue(a.isGo());
    }

    @Test
    void flightSpanningTwoHoursChecksBoth() {
        Instant h11 = H10.plusSeconds(3600);
        var windy = new WeatherSnapshot(h11, 20, 25, 0, 10_000);
        var a = WeatherAssessor.assess(List.of(calm(H10), windy), L, H10.plusSeconds(3000), H10.plusSeconds(4200));
        assertFalse(a.isGo());
    }

    @Test
    void noOverlappingHourMeansNotCovered() {
        var a = WeatherAssessor.assess(List.of(calm(H10)), L, H10.plusSeconds(7200), H10.plusSeconds(7800));
        assertFalse(a.covered());
        assertFalse(a.isGo());
    }

    @Test
    void windExactlyAtLimitIsStillGo() {
        var edge = new WeatherSnapshot(H10, 10.0, 12.0, 0.5, 1000);
        assertTrue(WeatherAssessor.assess(List.of(edge), L, H10, H10.plusSeconds(60)).isGo());
    }
}
