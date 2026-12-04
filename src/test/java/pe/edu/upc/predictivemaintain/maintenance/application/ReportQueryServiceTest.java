package pe.edu.upc.predictivemaintain.maintenance.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.maintenance.application.errors.MaintenanceError;
import pe.edu.upc.predictivemaintain.maintenance.application.errors.ReportError;
import pe.edu.upc.predictivemaintain.maintenance.application.internal.queryservices.ReportQueryServiceImpl;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.AssetEvent.EventType;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.AvailabilityReport;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.ComparisonRow;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.HistoryRow;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.OeeReport;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.Alert;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.Asset;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.DowntimeInterval;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.ProductionWindow;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.queries.GetAvailabilityReportQuery;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.queries.GetComparisonReportQuery;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.queries.GetHistoryExportQuery;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.queries.GetOeeReportQuery;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.AlertSeverity;
import pe.edu.upc.predictivemaintain.maintenance.domain.repositories.AssetActivityRepository;
import pe.edu.upc.predictivemaintain.maintenance.domain.repositories.DowntimeIntervalRepository;
import pe.edu.upc.predictivemaintain.maintenance.domain.repositories.ProductionWindowRepository;
import pe.edu.upc.predictivemaintain.maintenance.support.InMemoryAssetRepository;
import pe.edu.upc.predictivemaintain.shared.application.errors.ApplicationException;
import pe.edu.upc.predictivemaintain.shared.domain.exceptions.DomainValidationException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReportQueryServiceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID OTHER_TENANT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-10-10T12:00:00Z");

    /** The reporting window used by almost every test: 2026-10-01, one full day. */
    private static final Instant FROM = Instant.parse("2026-10-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-10-02T00:00:00Z");

    private InMemoryAssetRepository assets;
    private InMemoryActivityRepository activity;
    private InMemoryDowntimeRepository downtime;
    private InMemoryProductionWindowRepository productionWindows;
    private ReportQueryServiceImpl service;

    private Asset pump;
    private Asset fan;
    private Asset idleCompressor;

    @BeforeEach
    void setUp() {
        assets = new InMemoryAssetRepository();
        activity = new InMemoryActivityRepository();
        downtime = new InMemoryDowntimeRepository();
        productionWindows = new InMemoryProductionWindowRepository();
        service = new ReportQueryServiceImpl(assets, activity, downtime, productionWindows,
                Clock.fixed(NOW, ZoneOffset.UTC));

        pump = assets.addActive(TENANT, "PUMP-01", "Main pump");
        fan = assets.addActive(TENANT, "FAN-02", "Cooling fan");
        idleCompressor = assets.addActive(TENANT, "CMP-03", "Compressor");
    }

    // ---------------------------------------------------------------- TS-07 de punta a punta

    @Test
    @DisplayName("TS-07 - Sin eventos en la ventana: disponibilidad 100% y lista de eventos vacía")
    void availabilityWithoutEvents() {
        AvailabilityReport report = service.handle(new GetAvailabilityReportQuery(TENANT, pump.getId(), FROM, TO));

        assertThat(report.availabilityPercent()).isEqualTo(100.0);
        assertThat(report.downtimeSeconds()).isZero();
        assertThat(report.periodSeconds()).isEqualTo(86_400);
        assertThat(report.events()).isEmpty();
    }

    @Test
    @DisplayName("TS-07 - Una parada de 6 horas: 75% de disponibilidad y el evento aparece en el historial")
    void availabilityWithOneDowntime() {
        stop(pump, "2026-10-01T08:00:00Z", "2026-10-01T14:00:00Z");

        AvailabilityReport report = service.handle(new GetAvailabilityReportQuery(TENANT, pump.getId(), FROM, TO));

        assertThat(report.availabilityPercent()).isEqualTo(75.0);
        assertThat(report.downtimeSeconds()).isEqualTo(21_600);
        assertThat(report.events()).singleElement().satisfies(event -> {
            assertThat(event.type()).isEqualTo(EventType.DOWNTIME);
            assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-10-01T08:00:00Z"));
            assertThat(event.endedAt()).isEqualTo(Instant.parse("2026-10-01T14:00:00Z"));
        });
    }

    @Test
    @DisplayName("TS-07 - Una parada que cruza el borde de la ventana se recupera de la base y solo cuenta su parte interna")
    void availabilityWithAStopStraddlingTheBoundary() {
        stop(pump, "2026-09-30T20:00:00Z", "2026-10-01T04:00:00Z");   // 4 h inside the window

        AvailabilityReport report = service.handle(new GetAvailabilityReportQuery(TENANT, pump.getId(), FROM, TO));

        assertThat(report.downtimeSeconds()).isEqualTo(4 * 3600);
        assertThat(report.availabilityPercent()).isEqualTo(83.33);
        assertThat(report.events()).hasSize(1);
    }

    @Test
    @DisplayName("TS-07 - Alertas y paradas se mezclan en el historial, la más antigua primero")
    void availabilityEventsAreSortedOldestFirst() {
        stop(pump, "2026-10-01T12:00:00Z", "2026-10-01T13:00:00Z");
        alert(pump, AlertSeverity.CRITICAL, "2026-10-01T09:00:00Z");
        alert(pump, AlertSeverity.WARNING, "2026-10-01T18:00:00Z");

        AvailabilityReport report = service.handle(new GetAvailabilityReportQuery(TENANT, pump.getId(), FROM, TO));

        assertThat(report.events()).extracting(event -> event.type())
                .containsExactly(EventType.ALERT, EventType.DOWNTIME, EventType.ALERT);
    }

    @Test
    @DisplayName("TS-07 - Si el rango termina en el futuro, el periodo se corta en este momento")
    void availabilityPeriodIsCappedAtNow() {
        AvailabilityReport report = service.handle(new GetAvailabilityReportQuery(TENANT, pump.getId(),
                Instant.parse("2026-10-09T12:00:00Z"), Instant.parse("2026-10-20T00:00:00Z")));

        assertThat(report.period().to()).isEqualTo(NOW);
        assertThat(report.periodSeconds()).isEqualTo(86_400);
    }

    @Test
    @DisplayName("Un rango que empieza en el futuro se rechaza (el periodo recortado quedaría invertido)")
    void availabilityRangeStartingInTheFutureIsRefused() {
        assertThatThrownBy(() -> service.handle(new GetAvailabilityReportQuery(TENANT, pump.getId(),
                Instant.parse("2026-10-20T00:00:00Z"), Instant.parse("2026-10-21T00:00:00Z"))))
                .isInstanceOf(DomainValidationException.class)
                .hasMessage("validation.report.range-invalid");
    }

    @Test
    @DisplayName("Un activo de otra empresa se comporta como si no existiera")
    void availabilityOfAnotherTenantsAssetIsNotFound() {
        Asset foreign = assets.addActive(OTHER_TENANT, "X-1", "Foreign asset");

        assertThatThrownBy(() -> service.handle(new GetAvailabilityReportQuery(TENANT, foreign.getId(), FROM, TO)))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MaintenanceError.ASSET_NOT_FOUND));
    }

    // ---------------------------------------------------------------- US-15 comparativo

    @Test
    @DisplayName("US-15 - Varios activos en la misma ventana: una fila por activo, en el orden pedido")
    void comparisonOfSeveralAssetsOverTheSameWindow() {
        alert(pump, AlertSeverity.CRITICAL, "2026-10-01T03:00:00Z");
        alert(pump, AlertSeverity.WARNING, "2026-10-01T04:00:00Z");
        stop(pump, "2026-10-01T08:00:00Z", "2026-10-01T14:00:00Z");          // 6 h -> 75%
        alert(fan, AlertSeverity.WARNING, "2026-10-01T05:00:00Z");
        stop(fan, "2026-10-01T00:00:00Z", "2026-10-01T12:00:00Z");           // 12 h -> 50%

        List<ComparisonRow> rows = service.handle(
                new GetComparisonReportQuery(TENANT, List.of(fan.getId(), pump.getId()), FROM, TO));

        assertThat(rows).extracting(ComparisonRow::assetCode).containsExactly("FAN-02", "PUMP-01");
        ComparisonRow fanRow = rows.get(0);
        assertThat(fanRow.alerts()).isEqualTo(1);
        assertThat(fanRow.criticalAlerts()).isZero();
        assertThat(fanRow.stops()).isEqualTo(1);
        assertThat(fanRow.downtimeSeconds()).isEqualTo(12 * 3600);
        assertThat(fanRow.availabilityPercent()).isEqualTo(50.0);
        ComparisonRow pumpRow = rows.get(1);
        assertThat(pumpRow.alerts()).isEqualTo(2);
        assertThat(pumpRow.criticalAlerts()).isEqualTo(1);
        assertThat(pumpRow.stops()).isEqualTo(1);
        assertThat(pumpRow.availabilityPercent()).isEqualTo(75.0);
    }

    @Test
    @DisplayName("US-15 - Un activo sin datos en la ventana aparece con ceros y 100%, no se omite")
    void comparisonKeepsAnAssetWithoutData() {
        stop(pump, "2026-10-01T08:00:00Z", "2026-10-01T14:00:00Z");

        List<ComparisonRow> rows = service.handle(new GetComparisonReportQuery(TENANT,
                List.of(pump.getId(), idleCompressor.getId()), FROM, TO));

        assertThat(rows).hasSize(2);
        ComparisonRow idle = rows.get(1);
        assertThat(idle.assetCode()).isEqualTo("CMP-03");
        assertThat(idle.alerts()).isZero();
        assertThat(idle.criticalAlerts()).isZero();
        assertThat(idle.stops()).isZero();
        assertThat(idle.downtimeSeconds()).isZero();
        assertThat(idle.availabilityPercent()).isEqualTo(100.0);
    }

    @Test
    @DisplayName("US-15 - La actividad fuera de la ventana no se mezcla con la de la ventana")
    void comparisonIgnoresActivityOutsideTheWindow() {
        alert(pump, AlertSeverity.CRITICAL, "2026-09-30T23:59:59Z");
        alert(pump, AlertSeverity.CRITICAL, "2026-10-03T00:00:00Z");
        stop(pump, "2026-10-05T00:00:00Z", "2026-10-05T10:00:00Z");

        ComparisonRow row = service.handle(
                new GetComparisonReportQuery(TENANT, List.of(pump.getId()), FROM, TO)).get(0);

        assertThat(row.alerts()).isZero();
        assertThat(row.stops()).isZero();
        assertThat(row.availabilityPercent()).isEqualTo(100.0);
    }

    @Test
    @DisplayName("US-15 - Un mismo activo repetido en la petición se compara una sola vez")
    void comparisonDeduplicatesRepeatedAssets() {
        List<ComparisonRow> rows = service.handle(new GetComparisonReportQuery(TENANT,
                List.of(pump.getId(), pump.getId(), pump.getId()), FROM, TO));

        assertThat(rows).hasSize(1);
    }

    @Test
    @DisplayName("US-15 - Se aceptan de 1 a 20 activos: la lista vacía y 21 activos se rechazan")
    void comparisonAssetCountIsLimited() {
        assertThatThrownBy(() -> service.handle(new GetComparisonReportQuery(TENANT, List.of(), FROM, TO)))
                .isInstanceOf(DomainValidationException.class)
                .hasMessage("validation.report.assets-invalid");

        List<UUID> twenty = IntStream.range(0, 20)
                .mapToObj(i -> assets.addActive(TENANT, "BULK-" + i, "Bulk " + i).getId()).toList();
        assertThat(service.handle(new GetComparisonReportQuery(TENANT, twenty, FROM, TO))).hasSize(20);

        List<UUID> twentyOne = new ArrayList<>(twenty);
        twentyOne.add(assets.addActive(TENANT, "BULK-20", "Bulk 20").getId());
        assertThatThrownBy(() -> service.handle(new GetComparisonReportQuery(TENANT, twentyOne, FROM, TO)))
                .isInstanceOf(DomainValidationException.class);
    }

    @Test
    @DisplayName("US-15 - Si uno de los activos es de otra empresa o no existe, falla todo el comparativo")
    void comparisonFailsWhenAnAssetIsNotTheTenants() {
        Asset foreign = assets.addActive(OTHER_TENANT, "X-1", "Foreign asset");

        assertThatThrownBy(() -> service.handle(new GetComparisonReportQuery(TENANT,
                List.of(pump.getId(), foreign.getId()), FROM, TO)))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MaintenanceError.ASSET_NOT_FOUND));
    }

    // ---------------------------------------------------------------- US-16 filas de exportación

    @Test
    @DisplayName("US-16 - La exportación junta los eventos de todos los activos ordenados por fecha")
    void exportRowsAreSortedByDateAcrossAssets() {
        alert(fan, AlertSeverity.WARNING, "2026-10-01T10:00:00Z");
        stop(pump, "2026-10-01T06:00:00Z", "2026-10-01T07:00:00Z");
        alert(pump, AlertSeverity.CRITICAL, "2026-10-01T15:00:00Z");

        List<HistoryRow> rows = service.handle(
                new GetHistoryExportQuery(TENANT, List.of(pump.getId(), fan.getId()), FROM, TO));

        assertThat(rows).extracting(HistoryRow::assetCode).containsExactly("PUMP-01", "FAN-02", "PUMP-01");
        assertThat(rows).extracting(row -> row.event().occurredAt()).isSorted();
        assertThat(rows.get(0).assetName()).isEqualTo("Main pump");
    }

    @Test
    @DisplayName("US-16 - Sin nada que exportar la respuesta es REPORT_EMPTY (404), no un archivo vacío")
    void exportWithNothingToExportIsRefused() {
        assertThatThrownBy(() -> service.handle(
                new GetHistoryExportQuery(TENANT, List.of(pump.getId(), idleCompressor.getId()), FROM, TO)))
                .isInstanceOfSatisfying(ApplicationException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ReportError.REPORT_EMPTY);
                    assertThat(ex.getErrorCode().status()).isEqualTo(404);
                });
    }

    // ---------------------------------------------------------------- US-31 / TS-12 OEE

    @Test
    @DisplayName("US-31 - El OEE de un activo sale de las ventanas de producción que empiezan en el rango")
    void oeeIsComputedFromTheWindowsInTheRange() {
        window(pump, "2026-10-01T06:00:00Z", 28_800, 25_200, 1_000, 950, "20");

        OeeReport report = service.handle(new GetOeeReportQuery(TENANT, pump.getId(), FROM, TO));

        assertThat(report.windows()).isEqualTo(1);
        assertThat(report.availabilityPercent()).isEqualTo(87.5);
        assertThat(report.performancePercent()).isEqualTo(79.37);
        assertThat(report.qualityPercent()).isEqualTo(95.0);
        assertThat(report.oeePercent()).isEqualTo(65.97);
        assertThat(report.unavailableComponents()).isEmpty();
    }

    @Test
    @DisplayName("US-31 - Cada ventana pertenece al periodo en que empieza: la que empieza justo en el fin del rango no cuenta")
    void oeeWindowBelongsToThePeriodWhereItStarts() {
        window(pump, "2026-10-01T00:00:00Z", 3_600, 3_600, 180, 180, "20");   // starts at FROM: counts
        window(pump, "2026-10-02T00:00:00Z", 3_600, 1_800, 90, 90, "20");     // starts at TO: excluded
        window(pump, "2026-09-30T23:00:00Z", 7_200, 7_200, 360, 360, "20");   // starts before FROM: excluded

        OeeReport report = service.handle(new GetOeeReportQuery(TENANT, pump.getId(), FROM, TO));

        assertThat(report.windows()).isEqualTo(1);
        assertThat(report.availabilityPercent()).isEqualTo(100.0);
    }

    @Test
    @DisplayName("TS-12 - Un activo sin ventanas: los tres factores se listan como no disponibles y el OEE es null")
    void oeeWithoutDataListsEveryComponentAsUnavailable() {
        OeeReport report = service.handle(new GetOeeReportQuery(TENANT, pump.getId(), FROM, TO));

        assertThat(report.windows()).isZero();
        assertThat(report.availabilityPercent()).isNull();
        assertThat(report.performancePercent()).isNull();
        assertThat(report.qualityPercent()).isNull();
        assertThat(report.oeePercent()).isNull();
        assertThat(report.unavailableComponents()).containsExactly("AVAILABILITY", "PERFORMANCE", "QUALITY");
    }

    @Test
    @DisplayName("TS-12 - Si no se produjo nada, solo rendimiento y calidad faltan; la disponibilidad sí se informa")
    void oeeWithoutProductionKeepsAvailability() {
        window(pump, "2026-10-01T06:00:00Z", 28_800, 25_200, 0, 0, "20");

        OeeReport report = service.handle(new GetOeeReportQuery(TENANT, pump.getId(), FROM, TO));

        assertThat(report.availabilityPercent()).isEqualTo(87.5);
        assertThat(report.performancePercent()).isNull();
        assertThat(report.qualityPercent()).isNull();
        assertThat(report.oeePercent()).isNull();
        assertThat(report.unavailableComponents()).containsExactly("PERFORMANCE", "QUALITY");
    }

    @Test
    @DisplayName("US-31 - El OEE de un activo de otra empresa responde ASSET_NOT_FOUND")
    void oeeOfAnotherTenantsAssetIsNotFound() {
        Asset foreign = assets.addActive(OTHER_TENANT, "X-1", "Foreign asset");

        assertThatThrownBy(() -> service.handle(new GetOeeReportQuery(TENANT, foreign.getId(), FROM, TO)))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MaintenanceError.ASSET_NOT_FOUND));
    }

    // ---------------------------------------------------------------- helpers

    private void stop(Asset asset, String from, String to) {
        downtime.stops.add(DowntimeInterval.restore(UUID.randomUUID(), TENANT, asset.getId(),
                Instant.parse(from), Instant.parse(to)));
    }

    private void alert(Asset asset, AlertSeverity severity, String raisedAt) {
        activity.alerts.add(Alert.raise(TENANT, asset.getId(), UUID.randomUUID(), severity, null,
                Instant.parse(raisedAt)));
    }

    private void window(Asset asset, String startsAt, long planned, long operating, long units, long good,
                        String cycle) {
        Instant start = Instant.parse(startsAt);
        productionWindows.windows.add(ProductionWindow.record(TENANT, asset.getId(), start,
                start.plusSeconds(planned + 3600), planned, operating, units, good, new BigDecimal(cycle), NOW));
    }

    // ---------------------------------------------------------------- in-memory repositories

    private static class InMemoryActivityRepository implements AssetActivityRepository {
        final List<Alert> alerts = new ArrayList<>();

        @Override
        public List<Alert> findAlertsRaisedBetween(UUID tenantId, Collection<UUID> assetIds, Instant from,
                                                   Instant to) {
            return alerts.stream()
                    .filter(alert -> alert.getTenantId().equals(tenantId) && assetIds.contains(alert.getAssetId()))
                    .filter(alert -> !alert.getRaisedAt().isBefore(from) && !alert.getRaisedAt().isAfter(to))
                    .sorted((a, b) -> a.getRaisedAt().compareTo(b.getRaisedAt()))
                    .toList();
        }

        @Override
        public Set<UUID> findAssetIdsWithOpenAlerts(UUID tenantId, Collection<UUID> assetIds) {
            throw new UnsupportedOperationException("not needed by these tests");
        }
    }

    private static class InMemoryDowntimeRepository implements DowntimeIntervalRepository {
        final List<DowntimeInterval> stops = new ArrayList<>();

        @Override
        public DowntimeInterval save(DowntimeInterval interval) {
            stops.add(interval);
            return interval;
        }

        /** Same contract as the real query: every stop that overlaps [from, to], even partially. */
        @Override
        public List<DowntimeInterval> findOverlapping(UUID tenantId, Collection<UUID> assetIds, Instant from,
                                                      Instant to) {
            return stops.stream()
                    .filter(stop -> stop.getTenantId().equals(tenantId) && assetIds.contains(stop.getAssetId()))
                    .filter(stop -> stop.getStartedAt().isBefore(to) && stop.getEndedAt().isAfter(from))
                    .toList();
        }
    }

    private static class InMemoryProductionWindowRepository implements ProductionWindowRepository {
        final List<ProductionWindow> windows = new ArrayList<>();

        @Override
        public ProductionWindow save(ProductionWindow window) {
            windows.add(window);
            return window;
        }

        /** Same contract as the real query: windows that START inside [from, to). */
        @Override
        public List<ProductionWindow> findStartingBetween(UUID tenantId, Collection<UUID> assetIds, Instant from,
                                                          Instant to) {
            return windows.stream()
                    .filter(window -> window.getTenantId().equals(tenantId)
                            && assetIds.contains(window.getAssetId()))
                    .filter(window -> !window.getStartsAt().isBefore(from) && window.getStartsAt().isBefore(to))
                    .toList();
        }
    }
}
