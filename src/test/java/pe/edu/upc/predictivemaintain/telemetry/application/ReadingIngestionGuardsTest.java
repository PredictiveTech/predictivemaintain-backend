package pe.edu.upc.predictivemaintain.telemetry.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.maintenance.application.internal.commandservices.AssetCommandServiceImpl;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.Asset;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.DeactivateAssetCommand;
import pe.edu.upc.predictivemaintain.maintenance.interfaces.acl.MaintenanceContextFacade;
import pe.edu.upc.predictivemaintain.maintenance.support.InMemoryAssetRepository;
import pe.edu.upc.predictivemaintain.maintenance.support.InMemoryWorkOrderRepository;
import pe.edu.upc.predictivemaintain.shared.application.errors.ApplicationException;
import pe.edu.upc.predictivemaintain.shared.application.errors.ErrorCode;
import pe.edu.upc.predictivemaintain.shared.domain.model.valueobjects.PageQuery;
import pe.edu.upc.predictivemaintain.shared.domain.model.valueobjects.PagedResult;
import pe.edu.upc.predictivemaintain.subscription.application.errors.SubscriptionError;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.Subscription;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.SubscriptionPlan;
import pe.edu.upc.predictivemaintain.subscription.domain.model.valueobjects.Money;
import pe.edu.upc.predictivemaintain.subscription.interfaces.acl.SubscriptionContextFacade;
import pe.edu.upc.predictivemaintain.subscription.support.InMemorySubscriptionRepository;
import pe.edu.upc.predictivemaintain.subscription.support.RecordingCapacityReservationCommandService;
import pe.edu.upc.predictivemaintain.telemetry.application.errors.TelemetryError;
import pe.edu.upc.predictivemaintain.telemetry.application.internal.commandservices.ReadingCommandServiceImpl;
import pe.edu.upc.predictivemaintain.telemetry.application.internal.support.DeviceKeySupport;
import pe.edu.upc.predictivemaintain.telemetry.domain.model.aggregates.AnomalyDetection;
import pe.edu.upc.predictivemaintain.telemetry.domain.model.aggregates.Sensor;
import pe.edu.upc.predictivemaintain.telemetry.domain.model.aggregates.SensorReading;
import pe.edu.upc.predictivemaintain.telemetry.domain.model.aggregates.ThresholdRule;
import pe.edu.upc.predictivemaintain.telemetry.domain.model.commands.IngestReadingCommand;
import pe.edu.upc.predictivemaintain.telemetry.domain.model.valueobjects.Metric;
import pe.edu.upc.predictivemaintain.telemetry.domain.repositories.AnomalyDetectionRepository;
import pe.edu.upc.predictivemaintain.telemetry.domain.repositories.SensorReadingRepository;
import pe.edu.upc.predictivemaintain.telemetry.domain.repositories.SensorRepository;
import pe.edu.upc.predictivemaintain.telemetry.domain.repositories.ThresholdRuleRepository;
import pe.edu.upc.predictivemaintain.telemetry.domain.services.StatisticalAnomalyDetector;
import pe.edu.upc.predictivemaintain.telemetry.domain.services.StatisticalVerdict;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The two "gates" in front of a reading: the company's subscription must be valid (US-19) and the asset must be
 * active (US-13). The real ReadingCommandServiceImpl runs against the real facades; only persistence is in memory.
 */
class ReadingIngestionGuardsTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final String DEVICE_KEY = "pmk_test-device-key";
    private static final Instant NOW = Instant.parse("2026-11-10T12:00:00Z");

    private InMemorySubscriptionRepository subscriptions;
    private InMemoryAssetRepository assets;
    private InMemorySensorRepository sensors;
    private InMemorySensorReadingRepository readings;
    private RecordingCapacityReservationCommandService capacity;
    private ReadingCommandServiceImpl readingService;
    private AssetCommandServiceImpl assetService;

    private Asset pump;
    private Sensor sensor;
    private Subscription subscription;
    private int readingCounter;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        subscriptions = new InMemorySubscriptionRepository();
        assets = new InMemoryAssetRepository();
        sensors = new InMemorySensorRepository();
        readings = new InMemorySensorReadingRepository();
        capacity = new RecordingCapacityReservationCommandService();

        SubscriptionContextFacade subscriptionFacade =
                new SubscriptionContextFacade(null, capacity, null, subscriptions, clock);
        MaintenanceContextFacade maintenanceFacade = new MaintenanceContextFacade(assets, null);

        readingService = new ReadingCommandServiceImpl(sensors, readings, new NoRules(),
                new NoDetections(), maintenanceFacade, subscriptionFacade, new DisabledStatisticalDetector(),
                clock, 1, 600);
        assetService = new AssetCommandServiceImpl(assets, new InMemoryWorkOrderRepository(), subscriptionFacade);

        SubscriptionPlan plan = SubscriptionPlan.create("Pro", 20, Money.of("99.00", "USD"));
        subscription = subscriptions.save(Subscription.start(TENANT, plan, NOW.minus(Duration.ofDays(10)),
                NOW.plus(Duration.ofDays(20))));
        pump = assets.addActive(TENANT, "PUMP-01", "Main pump");
        sensor = sensors.save(Sensor.register(TENANT, pump.getId(), Metric.TEMPERATURE, "°C",
                DeviceKeySupport.hash(DEVICE_KEY)));
    }

    private IngestReadingCommand reading() {
        return new IngestReadingCommand(sensor.getId(), DEVICE_KEY, "src-" + (++readingCounter),
                new BigDecimal("55.5"), "°C", NOW);
    }

    private void assertRejectedWith(ErrorCode expected) {
        assertThatThrownBy(() -> readingService.handle(reading()))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(expected));
        assertThat(readings.stored).as("a rejected reading must not be stored").isEmpty();
        assertThat(sensor.getLastReceivedAt()).as("nor count as a reception").isNull();
    }

    // ---------------------------------------------------------------- US-19 escenario 2: suscripción no válida

    @Test
    @DisplayName("US-19 - Con la suscripción vigente la lectura se acepta y se guarda")
    void acceptedWithAValidSubscription() {
        var result = readingService.handle(reading());

        assertThat(result.created()).isTrue();
        assertThat(readings.stored).hasSize(1);
        assertThat(sensor.getLastReceivedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("US-19 - Con la suscripción vencida las lecturas se rechazan con 403 SUBSCRIPTION_NOT_ACTIVE")
    void rejectedWhenTheSubscriptionExpired() {
        subscriptions.subscriptions.clear();
        subscriptions.save(expiredAt(NOW.minusSeconds(1)));

        assertRejectedWith(SubscriptionError.SUBSCRIPTION_NOT_ACTIVE);
        assertThat(SubscriptionError.SUBSCRIPTION_NOT_ACTIVE.status()).isEqualTo(403);
    }

    @Test
    @DisplayName("US-19 - En el segundo exacto del vencimiento ya se rechaza; un segundo antes todavía se acepta")
    void theExpiryInstantIsTheBoundary() {
        subscriptions.subscriptions.clear();
        subscriptions.save(expiredAt(NOW));
        assertRejectedWith(SubscriptionError.SUBSCRIPTION_NOT_ACTIVE);

        subscriptions.subscriptions.clear();
        subscriptions.save(expiredAt(NOW.plusSeconds(1)));
        assertThat(readingService.handle(reading()).created()).isTrue();
    }

    @Test
    @DisplayName("US-19 - Una suscripción suspendida rechaza las lecturas aunque su fecha siga vigente")
    void rejectedWhenSuspended() {
        subscription.suspend();

        assertRejectedWith(SubscriptionError.SUBSCRIPTION_NOT_ACTIVE);
    }

    @Test
    @DisplayName("US-19 - Una suscripción cancelada rechaza las lecturas")
    void rejectedWhenCancelled() {
        subscription.cancel();

        assertRejectedWith(SubscriptionError.SUBSCRIPTION_NOT_ACTIVE);
    }

    @Test
    @DisplayName("US-19 - Una suscripción que todavía no empezó rechaza las lecturas")
    void rejectedBeforeTheSubscriptionStarts() {
        subscriptions.subscriptions.clear();
        subscriptions.save(Subscription.start(TENANT, SubscriptionPlan.create("Pro", 20, Money.of("1.00", "USD")),
                NOW.plusSeconds(60), NOW.plus(Duration.ofDays(30))));

        assertRejectedWith(SubscriptionError.SUBSCRIPTION_NOT_ACTIVE);
    }

    @Test
    @DisplayName("US-19 - Una empresa sin ninguna suscripción tampoco puede enviar lecturas")
    void rejectedWithoutAnySubscription() {
        subscriptions.subscriptions.clear();

        assertRejectedWith(SubscriptionError.SUBSCRIPTION_NOT_ACTIVE);
    }

    @Test
    @DisplayName("US-19 - Al renovar una suscripción vencida las lecturas vuelven a aceptarse")
    void readingsResumeAfterRenewal() {
        subscriptions.subscriptions.clear();
        Subscription expired = subscriptions.save(expiredAt(NOW.minus(Duration.ofDays(2))));
        assertThatThrownBy(() -> readingService.handle(reading())).isInstanceOf(ApplicationException.class);

        expired.renew(NOW, 30);                                   // renewed from now, since it had expired

        assertThat(readingService.handle(reading()).created()).isTrue();
    }

    @Test
    @DisplayName("US-19 - La suscripción de otra empresa no habilita lecturas de esta")
    void anotherTenantsSubscriptionDoesNotCount() {
        subscriptions.subscriptions.clear();
        SubscriptionPlan plan = SubscriptionPlan.create("Pro", 20, Money.of("1.00", "USD"));
        subscriptions.save(Subscription.start(UUID.randomUUID(), plan, NOW.minus(Duration.ofDays(1)),
                NOW.plus(Duration.ofDays(30))));

        assertRejectedWith(SubscriptionError.SUBSCRIPTION_NOT_ACTIVE);
    }

    // ---------------------------------------------------------------- US-13: tras desactivar, los sensores dejan de aceptar

    @Test
    @DisplayName("US-13 - Después de desactivar el activo, sus sensores dejan de aceptar lecturas (409 ASSET_INACTIVE)")
    void sensorsStopAcceptingReadingsAfterDeactivation() {
        assertThat(readingService.handle(reading()).created()).isTrue();         // before: accepted
        readings.stored.clear();
        sensor.recordReception(NOW.minusSeconds(60));                            // keep the rate limit out of the way

        assetService.handle(new DeactivateAssetCommand(TENANT, pump.getId()));

        assertThatThrownBy(() -> readingService.handle(reading()))
                .isInstanceOfSatisfying(ApplicationException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(TelemetryError.ASSET_INACTIVE);
                    assertThat(ex.getErrorCode().status()).isEqualTo(409);
                });
        assertThat(readings.stored).isEmpty();
    }

    @Test
    @DisplayName("US-13 - La desactivación forzada (con órdenes abiertas) también corta las lecturas")
    void forcedDeactivationAlsoStopsReadings() {
        assetService.handle(new DeactivateAssetCommand(TENANT, pump.getId(), true));

        assertRejectedWith(TelemetryError.ASSET_INACTIVE);
    }

    @Test
    @DisplayName("US-13 - Un sensor de otro activo, todavía activo, sigue aceptando lecturas")
    void otherAssetsKeepReporting() {
        Asset fan = assets.addActive(TENANT, "FAN-02", "Cooling fan");
        Sensor fanSensor = sensors.save(Sensor.register(TENANT, fan.getId(), Metric.VIBRATION, "mm/s",
                DeviceKeySupport.hash(DEVICE_KEY)));

        assetService.handle(new DeactivateAssetCommand(TENANT, pump.getId()));

        var result = readingService.handle(new IngestReadingCommand(fanSensor.getId(), DEVICE_KEY, "fan-1",
                new BigDecimal("2.1"), "mm/s", NOW));
        assertThat(result.created()).isTrue();
    }

    // ---------------------------------------------------------------- helpers

    private Subscription expiredAt(Instant endsAt) {
        return Subscription.start(TENANT, SubscriptionPlan.create("Pro", 20, Money.of("99.00", "USD")),
                endsAt.minus(Duration.ofDays(30)), endsAt);
    }

    // ---------------------------------------------------------------- in-memory collaborators

    private static class InMemorySensorRepository implements SensorRepository {
        final Map<UUID, Sensor> sensors = new HashMap<>();

        @Override
        public Sensor save(Sensor sensor) {
            sensors.put(sensor.getId(), sensor);
            return sensor;
        }

        @Override
        public Optional<Sensor> findById(UUID id) {
            return Optional.ofNullable(sensors.get(id));
        }

        @Override
        public Optional<Sensor> findByIdAndTenantId(UUID id, UUID tenantId) {
            return findById(id).filter(sensor -> sensor.getTenantId().equals(tenantId));
        }

        @Override
        public List<Sensor> findByAssetId(UUID tenantId, UUID assetId) {
            return sensors.values().stream().filter(sensor -> sensor.getAssetId().equals(assetId)).toList();
        }

        @Override
        public List<Sensor> findByAssetIds(UUID tenantId, Collection<UUID> assetIds) {
            return sensors.values().stream().filter(sensor -> assetIds.contains(sensor.getAssetId())).toList();
        }
    }

    private static class InMemorySensorReadingRepository implements SensorReadingRepository {
        final List<SensorReading> stored = new ArrayList<>();

        @Override
        public SensorReading save(SensorReading reading) {
            stored.add(reading);
            return reading;
        }

        @Override
        public Optional<SensorReading> findBySensorIdAndSourceKey(UUID tenantId, UUID sensorId, String sourceKey) {
            return stored.stream()
                    .filter(reading -> reading.getSensorId().equals(sensorId)
                            && reading.getSourceKey().equals(sourceKey))
                    .findFirst();
        }

        @Override
        public Optional<SensorReading> findLatestBySensorId(UUID tenantId, UUID sensorId) {
            return stored.stream().filter(reading -> reading.getSensorId().equals(sensorId))
                    .max(Comparator.comparing(SensorReading::getMeasuredAt));
        }

        @Override
        public List<SensorReading> findRecentBySensorId(UUID tenantId, UUID sensorId, int limit) {
            return stored.stream().filter(reading -> reading.getSensorId().equals(sensorId))
                    .sorted(Comparator.comparing(SensorReading::getMeasuredAt).reversed()).limit(limit).toList();
        }

        @Override
        public PagedResult<SensorReading> search(UUID tenantId, Collection<UUID> sensorIds, Instant from,
                                                 Instant to, PageQuery page) {
            throw new UnsupportedOperationException("not needed by these tests");
        }
    }

    /** No sensor has a threshold rule: these tests are about who may send, not about what the value means. */
    private static class NoRules implements ThresholdRuleRepository {
        @Override
        public ThresholdRule save(ThresholdRule rule) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<ThresholdRule> findBySensorId(UUID tenantId, UUID sensorId) {
            return Optional.empty();
        }

        @Override
        public List<ThresholdRule> findBySensorIds(UUID tenantId, Collection<UUID> sensorIds) {
            return List.of();
        }
    }

    private static class NoDetections implements AnomalyDetectionRepository {
        @Override
        public AnomalyDetection save(AnomalyDetection detection) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AnomalyDetection> findByReadingId(UUID tenantId, UUID readingId) {
            return Optional.empty();
        }
    }

    private static class DisabledStatisticalDetector implements StatisticalAnomalyDetector {
        @Override
        public boolean enabled() {
            return false;
        }

        @Override
        public int windowSize() {
            return 0;
        }

        @Override
        public StatisticalVerdict analyze(double[] history, double current) {
            throw new UnsupportedOperationException();
        }
    }
}
