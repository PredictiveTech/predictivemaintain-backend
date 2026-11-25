package pe.edu.upc.predictivemaintain.maintenance.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.DowntimeInterval;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.ReportPeriod;
import pe.edu.upc.predictivemaintain.maintenance.domain.services.AvailabilityCalculator;
import pe.edu.upc.predictivemaintain.shared.domain.exceptions.DomainValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AvailabilityCalculatorTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID ASSET = UUID.randomUUID();

    /** One full day: 86 400 seconds. */
    private static final ReportPeriod DAY =
            new ReportPeriod(Instant.parse("2026-10-01T00:00:00Z"), Instant.parse("2026-10-02T00:00:00Z"));

    private static DowntimeInterval stop(String from, String to) {
        return DowntimeInterval.restore(UUID.randomUUID(), TENANT, ASSET, Instant.parse(from), Instant.parse(to));
    }

    private static double availability(ReportPeriod period, DowntimeInterval... stops) {
        long downtime = AvailabilityCalculator.downtimeSeconds(period, List.of(stops));
        return AvailabilityCalculator.availabilityPercent(period.seconds(), downtime);
    }

    // ---------------------------------------------------------------- TS-07

    @Test
    @DisplayName("TS-07 - Una ventana sin paradas tiene 100% de disponibilidad y 0 segundos de parada")
    void fullUptimeIsOneHundredPercent() {
        assertThat(AvailabilityCalculator.downtimeSeconds(DAY, List.of())).isZero();
        assertThat(availability(DAY)).isEqualTo(100.0);
    }

    @Test
    @DisplayName("TS-07 - Una parada de 6 horas en un día da 75% de disponibilidad")
    void oneDowntimeIntervalReducesAvailability() {
        DowntimeInterval sixHours = stop("2026-10-01T08:00:00Z", "2026-10-01T14:00:00Z");

        assertThat(AvailabilityCalculator.downtimeSeconds(DAY, List.of(sixHours))).isEqualTo(6 * 3600);
        assertThat(availability(DAY, sixHours)).isEqualTo(75.0);
    }

    @Test
    @DisplayName("TS-07 - Una parada que empieza antes de la ventana solo cuenta la parte que cae dentro")
    void stopStraddlingTheStartIsClipped() {
        // 20:00 of the previous day to 04:00: only the 4 hours after midnight belong to the window.
        DowntimeInterval straddling = stop("2026-09-30T20:00:00Z", "2026-10-01T04:00:00Z");

        assertThat(AvailabilityCalculator.downtimeSeconds(DAY, List.of(straddling))).isEqualTo(4 * 3600);
        assertThat(availability(DAY, straddling)).isEqualTo(83.33);
    }

    @Test
    @DisplayName("TS-07 - Una parada que termina después de la ventana solo cuenta la parte que cae dentro")
    void stopStraddlingTheEndIsClipped() {
        // 22:00 to 03:00 of the next day: only the last 2 hours of the window count.
        DowntimeInterval straddling = stop("2026-10-01T22:00:00Z", "2026-10-02T03:00:00Z");

        assertThat(AvailabilityCalculator.downtimeSeconds(DAY, List.of(straddling))).isEqualTo(2 * 3600);
        assertThat(availability(DAY, straddling)).isEqualTo(91.67);
    }

    @Test
    @DisplayName("TS-07 - Una parada que cubre toda la ventana (y más) deja 0% de disponibilidad, nunca negativa")
    void stopCoveringTheWholeWindowGivesZero() {
        DowntimeInterval huge = stop("2026-09-29T00:00:00Z", "2026-10-05T00:00:00Z");

        assertThat(AvailabilityCalculator.downtimeSeconds(DAY, List.of(huge))).isEqualTo(86_400);
        assertThat(availability(DAY, huge)).isEqualTo(0.0);
    }

    @Test
    @DisplayName("TS-07 - Una parada fuera de la ventana, o que solo la toca en un borde, no cuenta")
    void stopsOutsideOrTouchingTheBoundaryAreIgnored() {
        DowntimeInterval before = stop("2026-09-30T00:00:00Z", "2026-09-30T06:00:00Z");
        DowntimeInterval endsExactlyAtStart = stop("2026-09-30T18:00:00Z", "2026-10-01T00:00:00Z");
        DowntimeInterval startsExactlyAtEnd = stop("2026-10-02T00:00:00Z", "2026-10-02T05:00:00Z");

        assertThat(AvailabilityCalculator.downtimeSeconds(DAY, List.of(before, endsExactlyAtStart, startsExactlyAtEnd)))
                .isZero();
    }

    @Test
    @DisplayName("TS-07 - Paradas que se solapan se fusionan: el segundo en que coinciden se cuenta una sola vez")
    void overlappingStopsAreCountedOnce() {
        DowntimeInterval first = stop("2026-10-01T00:00:00Z", "2026-10-01T06:00:00Z");
        DowntimeInterval overlapping = stop("2026-10-01T04:00:00Z", "2026-10-01T10:00:00Z");
        DowntimeInterval contained = stop("2026-10-01T05:00:00Z", "2026-10-01T06:00:00Z");

        assertThat(AvailabilityCalculator.downtimeSeconds(DAY, List.of(first, overlapping, contained)))
                .isEqualTo(10 * 3600);
        assertThat(availability(DAY, first, overlapping, contained)).isEqualTo(58.33);
    }

    @Test
    @DisplayName("TS-07 - Paradas separadas se suman, aunque lleguen desordenadas")
    void separateStopsAreAddedUp() {
        DowntimeInterval later = stop("2026-10-01T20:00:00Z", "2026-10-01T22:00:00Z");
        DowntimeInterval earlier = stop("2026-10-01T01:00:00Z", "2026-10-01T03:00:00Z");

        assertThat(AvailabilityCalculator.downtimeSeconds(DAY, List.of(later, earlier))).isEqualTo(4 * 3600);
    }

    // ---------------------------------------------------------------- división por cero

    @Test
    @DisplayName("TS-07 - Un periodo sin tiempo no divide por cero: no hubo nada que perder y la disponibilidad es 100%")
    void zeroLengthPeriodDoesNotDivideByZero() {
        assertThat(AvailabilityCalculator.availabilityPercent(0, 0)).isEqualTo(100.0);
        assertThat(AvailabilityCalculator.availabilityPercent(0, 3600)).isEqualTo(100.0);
        assertThat(AvailabilityCalculator.availabilityPercent(-5, 0)).isEqualTo(100.0);
    }

    @Test
    @DisplayName("TS-07 - Un rango vacío o invertido ni siquiera llega al cálculo: se rechaza al crear el periodo")
    void emptyOrInvertedRangeIsRefused() {
        Instant noon = Instant.parse("2026-10-01T12:00:00Z");

        assertThatThrownBy(() -> new ReportPeriod(noon, noon))
                .isInstanceOf(DomainValidationException.class)
                .hasMessage("validation.report.range-invalid");
        assertThatThrownBy(() -> new ReportPeriod(noon, noon.minusSeconds(1)))
                .isInstanceOf(DomainValidationException.class);
    }

    @Test
    @DisplayName("El periodo no puede superar 366 días, y el límite exacto sí se acepta")
    void periodIsLimitedTo366Days() {
        Instant from = Instant.parse("2025-01-01T00:00:00Z");

        assertThat(new ReportPeriod(from, from.plusSeconds(366L * 86_400)).seconds()).isEqualTo(366L * 86_400);
        assertThatThrownBy(() -> new ReportPeriod(from, from.plusSeconds(366L * 86_400 + 1)))
                .isInstanceOf(DomainValidationException.class)
                .hasMessage("validation.report.range-too-large");
    }

    @Test
    @DisplayName("El final del periodo nunca pasa del momento actual")
    void periodEndIsCappedAtNow() {
        Instant now = Instant.parse("2026-10-10T12:00:00Z");

        ReportPeriod capped = ReportPeriod.until(Instant.parse("2026-10-09T00:00:00Z"),
                Instant.parse("2026-10-20T00:00:00Z"), now);

        assertThat(capped.to()).isEqualTo(now);
    }

    @Test
    @DisplayName("Los porcentajes se redondean a dos decimales")
    void percentagesHaveTwoDecimals() {
        assertThat(AvailabilityCalculator.availabilityPercent(3, 1)).isEqualTo(66.67);
        assertThat(AvailabilityCalculator.availabilityPercent(3, 2)).isEqualTo(33.33);
    }
}
