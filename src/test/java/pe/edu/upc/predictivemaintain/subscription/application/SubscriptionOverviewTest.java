package pe.edu.upc.predictivemaintain.subscription.application;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.subscription.application.queryservices.SubscriptionOverview;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.Subscription;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.SubscriptionPlan;
import pe.edu.upc.predictivemaintain.subscription.domain.model.valueobjects.Money;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SubscriptionOverviewTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-10T12:00:00Z");

    private static SubscriptionOverview overview(int assetLimit, long used) {
        return overview(assetLimit, used, NOW.plus(Duration.ofDays(30)));
    }

    private static SubscriptionOverview overview(int assetLimit, long used, Instant endsAt) {
        SubscriptionPlan plan = SubscriptionPlan.create("Plan " + assetLimit, assetLimit, Money.of("10.00", "USD"));
        Subscription subscription = Subscription.start(TENANT, plan, NOW.minus(Duration.ofDays(60)), endsAt);
        return new SubscriptionOverview(subscription, plan, used, NOW);
    }

    // ---------------------------------------------------------------- US-18: nearLimit al 90%

    @Test
    @DisplayName("US-18 - nearLimit es false con 8 de 10 activos (80%)")
    void below90PercentIsNotNearLimit() {
        assertThat(overview(10, 8).nearLimit()).isFalse();
    }

    @Test
    @DisplayName("US-18 - nearLimit pasa a true justo al llegar al 90%: 9 de 10 activos")
    void exactly90PercentIsNearLimit() {
        assertThat(overview(10, 9).nearLimit()).isTrue();
        assertThat(overview(10, 9).usagePercent()).isEqualTo(90.0);
    }

    @Test
    @DisplayName("US-18 - nearLimit sigue en true al 100% del cupo")
    void fullCapacityIsNearLimit() {
        SubscriptionOverview full = overview(10, 10);

        assertThat(full.nearLimit()).isTrue();
        assertThat(full.availableAssets()).isZero();
        assertThat(full.usagePercent()).isEqualTo(100.0);
    }

    @Test
    @DisplayName("US-18 - El umbral se cruza entre 17 y 18 de 20 activos (89.99% no, 90% sí)")
    void flipsBetweenTheTwoNeighbouringCounts() {
        assertThat(overview(20, 17).nearLimit()).isFalse();   // 85%
        assertThat(overview(20, 18).nearLimit()).isTrue();    // 90%
    }

    @Test
    @DisplayName("US-18 - Con un límite cuyo 90% no es entero (15 -> 13.5) se pasa al llegar a 14, no a 13")
    void nonIntegerThreshold() {
        assertThat(overview(15, 13).nearLimit()).isFalse();   // 86.67%
        assertThat(overview(15, 14).nearLimit()).isTrue();    // 93.33%
    }

    @Test
    @DisplayName("US-18 - Con un plan de 1 activo, 0 en uso no avisa y 1 en uso sí")
    void tinyPlan() {
        assertThat(overview(1, 0).nearLimit()).isFalse();
        assertThat(overview(1, 1).nearLimit()).isTrue();
    }

    @Test
    @DisplayName("US-18 - El cupo disponible y el porcentaje de uso acompañan al aviso")
    void availableAndUsagePercent() {
        SubscriptionOverview overview = overview(3, 1);

        assertThat(overview.availableAssets()).isEqualTo(2);
        assertThat(overview.usagePercent()).isEqualTo(33.33);
    }

    @Test
    @DisplayName("US-18 - Con más activos que el límite (tras un cambio de plan antiguo) el cupo disponible nunca es negativo")
    void availableAssetsNeverNegative() {
        assertThat(overview(5, 7).availableAssets()).isZero();
    }

    @Test
    @DisplayName("US-18 - La suscripción conserva el límite contratado aunque cambie después el límite del plan")
    void usesTheLimitKeptInTheSubscription() {
        SubscriptionPlan plan = SubscriptionPlan.create("Pro", 10, Money.of("10.00", "USD"));
        Subscription subscription = Subscription.start(TENANT, plan, NOW.minus(Duration.ofDays(1)),
                NOW.plus(Duration.ofDays(30)));
        plan.changeLimit(100);                               // the commercial offer grows later

        SubscriptionOverview overview = new SubscriptionOverview(subscription, plan, 9, NOW);

        assertThat(overview.nearLimit()).isTrue();           // still judged against the contracted 10
    }

    // ---------------------------------------------------------------- US-19: expiresSoon a 7 días

    @Test
    @DisplayName("US-19 - expiresSoon es true con exactamente 7 días restantes")
    void sevenDaysLeftExpiresSoon() {
        SubscriptionOverview overview = overview(10, 1, NOW.plus(Duration.ofDays(7)));

        assertThat(overview.daysRemaining()).isEqualTo(7);
        assertThat(overview.expiresSoon()).isTrue();
    }

    @Test
    @DisplayName("US-19 - Con 7 días y 1 segundo se cuentan 8 días (se redondea hacia arriba) y todavía no avisa")
    void sevenDaysAndOneSecondDoesNotWarnYet() {
        SubscriptionOverview overview = overview(10, 1, NOW.plus(Duration.ofDays(7)).plusSeconds(1));

        assertThat(overview.daysRemaining()).isEqualTo(8);
        assertThat(overview.expiresSoon()).isFalse();
    }

    @Test
    @DisplayName("US-19 - Con 23 horas restantes se cuenta 1 día")
    void lessThanADayCountsAsOneDay() {
        SubscriptionOverview overview = overview(10, 1, NOW.plus(Duration.ofHours(23)));

        assertThat(overview.daysRemaining()).isEqualTo(1);
        assertThat(overview.expiresSoon()).isTrue();
    }

    @Test
    @DisplayName("US-19 - Con 30 días restantes no hay aviso")
    void thirtyDaysLeftDoesNotWarn() {
        SubscriptionOverview overview = overview(10, 1);

        assertThat(overview.daysRemaining()).isEqualTo(30);
        assertThat(overview.expiresSoon()).isFalse();
        assertThat(overview.expired()).isFalse();
    }

    @Test
    @DisplayName("US-19 - En el instante exacto del vencimiento ya está vencida: expiresSoon se apaga y se deja de monitorear")
    void expiredAtTheExactEndInstant() {
        SubscriptionOverview overview = overview(10, 1, NOW);

        assertThat(overview.expired()).isTrue();
        assertThat(overview.daysRemaining()).isZero();
        assertThat(overview.expiresSoon()).isFalse();
        assertThat(overview.monitoringAllowed()).isFalse();
    }

    @Test
    @DisplayName("US-19 - Un segundo antes del vencimiento todavía se monitorea")
    void oneSecondBeforeTheEndMonitoringIsStillAllowed() {
        SubscriptionOverview overview = overview(10, 1, NOW.plusSeconds(1));

        assertThat(overview.expired()).isFalse();
        assertThat(overview.monitoringAllowed()).isTrue();
        assertThat(overview.expiresSoon()).isTrue();
        assertThat(overview.daysRemaining()).isEqualTo(1);
    }

    @Test
    @DisplayName("US-19 - Una suscripción suspendida vigente por fecha no permite el monitoreo")
    void suspendedSubscriptionDoesNotAllowMonitoring() {
        SubscriptionOverview overview = overview(10, 1);
        overview.subscription().suspend();

        assertThat(overview.expired()).isFalse();
        assertThat(overview.monitoringAllowed()).isFalse();
    }

    @Test
    @DisplayName("US-19 - Una suscripción vencida hace tiempo informa 0 días y no avisa 'pronto'")
    void longExpiredSubscription() {
        SubscriptionOverview overview = overview(10, 1, NOW.minus(Duration.ofDays(40)));

        assertThat(overview.expired()).isTrue();
        assertThat(overview.daysRemaining()).isZero();
        assertThat(overview.expiresSoon()).isFalse();
    }
}
