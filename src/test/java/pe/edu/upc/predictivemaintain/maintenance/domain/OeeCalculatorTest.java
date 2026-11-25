package pe.edu.upc.predictivemaintain.maintenance.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.ProductionWindow;
import pe.edu.upc.predictivemaintain.maintenance.domain.services.OeeCalculator;
import pe.edu.upc.predictivemaintain.maintenance.domain.services.OeeCalculator.OeeFigures;
import pe.edu.upc.predictivemaintain.shared.domain.exceptions.DomainValidationException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OeeCalculatorTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID ASSET = UUID.randomUUID();
    private static final Instant START = Instant.parse("2026-10-01T06:00:00Z");
    private static final Instant NOW = Instant.parse("2026-10-10T00:00:00Z");

    /** A window validated by the aggregate: it cannot hold impossible numbers. */
    private static ProductionWindow window(long planned, long operating, long units, long good, String cycle) {
        return ProductionWindow.record(TENANT, ASSET, START, START.plusSeconds(planned + 3600),
                planned, operating, units, good, new BigDecimal(cycle), NOW);
    }

    /** A window rebuilt from storage, which bypasses the validation (legacy or partial rows). */
    private static ProductionWindow restored(long planned, long operating, long units, long good, String cycle) {
        return ProductionWindow.restore(UUID.randomUUID(), TENANT, ASSET, START, START.plusSeconds(86_400),
                planned, operating, units, good, new BigDecimal(cycle));
    }

    // ---------------------------------------------------------------- US-31 / TS-12: A x P x Q

    @Test
    @DisplayName("US-31 - OEE = disponibilidad x rendimiento x calidad (87.5% x 79.37% x 95% = 65.97%)")
    void oeeIsTheProductOfTheThreeFactors() {
        // 8 h planned, 7 h running -> A = 87.5%. 1000 units x 20 s ideal = 20 000 s of 25 200 s -> P = 79.37%.
        // 950 good of 1000 -> Q = 95%.
        OeeFigures figures = OeeCalculator.compute(List.of(window(28_800, 25_200, 1_000, 950, "20")));

        assertThat(figures.availability()).isEqualTo(87.5);
        assertThat(figures.performance()).isEqualTo(79.37);
        assertThat(figures.quality()).isEqualTo(95.0);
        assertThat(figures.oee()).isEqualTo(65.97);
    }

    @Test
    @DisplayName("US-31 - Sin pérdidas de ningún tipo el OEE es 100%")
    void perfectProductionIsOneHundredPercent() {
        OeeFigures figures = OeeCalculator.compute(List.of(window(3_600, 3_600, 180, 180, "20")));

        assertThat(figures).isEqualTo(new OeeFigures(100.0, 100.0, 100.0, 100.0));
    }

    @Test
    @DisplayName("US-31 - Con varias ventanas se suman los tiempos y las unidades; no se promedian los porcentajes")
    void severalWindowsAreSummedNotAveraged() {
        // Window 1 is perfect (3600/3600, 180 units x 20 s, all good).
        // Window 2 planned 3600 but ran 1800 and produced nothing.
        // Totals: planned 7200, operating 5400, ideal 3600 s, 180 good of 180.
        OeeFigures figures = OeeCalculator.compute(List.of(
                window(3_600, 3_600, 180, 180, "20"),
                window(3_600, 1_800, 0, 0, "20")));

        assertThat(figures.availability()).isEqualTo(75.0);
        assertThat(figures.performance()).isEqualTo(66.67);
        assertThat(figures.quality()).isEqualTo(100.0);
        assertThat(figures.oee()).isEqualTo(50.0);
    }

    // ---------------------------------------------------------------- TS-12: un factor sin datos

    @Test
    @DisplayName("TS-12 - Sin ventanas de producción ningún factor se puede calcular: todo es null, no cero")
    void noWindowsMeansNothingIsAvailable() {
        OeeFigures figures = OeeCalculator.compute(List.of());

        assertThat(figures).isEqualTo(new OeeFigures(null, null, null, null));
    }

    @Test
    @DisplayName("TS-12 - Sin unidades producidas, rendimiento y calidad son null y el OEE también; la disponibilidad se conserva")
    void noUnitsMakesPerformanceQualityAndOeeNull() {
        OeeFigures figures = OeeCalculator.compute(List.of(window(28_800, 25_200, 0, 0, "20")));

        assertThat(figures.availability()).isEqualTo(87.5);
        assertThat(figures.performance()).isNull();
        assertThat(figures.quality()).isNull();
        assertThat(figures.oee()).isNull();
    }

    @Test
    @DisplayName("TS-12 - Si no hubo tiempo planificado la disponibilidad es null (no se divide por cero) y el OEE también")
    void noPlannedTimeMakesAvailabilityNull() {
        OeeFigures figures = OeeCalculator.compute(List.of(restored(0, 0, 100, 90, "10")));

        assertThat(figures.availability()).isNull();
        assertThat(figures.performance()).isNull();          // operating time is 0: no division either
        assertThat(figures.quality()).isEqualTo(90.0);
        assertThat(figures.oee()).isNull();
    }

    @Test
    @DisplayName("TS-12 - Con tiempo planificado pero sin operar, la disponibilidad es 0% (un cero real, no un null)")
    void plannedButNeverOperatedIsZeroNotNull() {
        OeeFigures figures = OeeCalculator.compute(List.of(window(3_600, 0, 0, 0, "20")));

        assertThat(figures.availability()).isEqualTo(0.0);
        assertThat(figures.performance()).isNull();
        assertThat(figures.quality()).isNull();
        assertThat(figures.oee()).isNull();
    }

    @Test
    @DisplayName("TS-12 - Si solo falta el rendimiento (operando 0 con unidades), disponibilidad y calidad se calculan y el OEE es null")
    void onlyPerformanceMissingKeepsTheOtherTwo() {
        OeeFigures figures = OeeCalculator.compute(List.of(restored(3_600, 0, 50, 45, "10")));

        assertThat(figures.availability()).isEqualTo(0.0);
        assertThat(figures.performance()).isNull();
        assertThat(figures.quality()).isEqualTo(90.0);
        assertThat(figures.oee()).isNull();
    }

    // ---------------------------------------------------------------- datos imposibles se rechazan al grabar

    @Test
    @DisplayName("Una ventana sin tiempo planificado no se puede registrar")
    void windowWithoutPlannedTimeIsRefused() {
        assertThatThrownBy(() -> window(0, 0, 0, 0, "20"))
                .isInstanceOf(DomainValidationException.class)
                .hasMessage("validation.production-window.seconds-invalid");
    }

    @Test
    @DisplayName("Una ventana con más unidades buenas que producidas no se puede registrar")
    void goodUnitsCannotExceedTotalUnits() {
        assertThatThrownBy(() -> window(3_600, 3_600, 100, 101, "20"))
                .isInstanceOf(DomainValidationException.class)
                .hasMessage("validation.production-window.units-invalid");
    }

    @Test
    @DisplayName("Una ventana que produce más rápido que el ciclo ideal no se puede registrar")
    void cannotProduceFasterThanTheIdealCycle() {
        // 200 units x 20 s = 4000 s needed, only 3600 s operating.
        assertThatThrownBy(() -> window(3_600, 3_600, 200, 200, "20"))
                .isInstanceOf(DomainValidationException.class)
                .hasMessage("validation.production-window.performance-invalid");
    }
}
