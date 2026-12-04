package pe.edu.upc.predictivemaintain.subscription.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.shared.application.errors.ApplicationException;
import pe.edu.upc.predictivemaintain.shared.domain.exceptions.DomainConflictException;
import pe.edu.upc.predictivemaintain.subscription.application.errors.SubscriptionError;
import pe.edu.upc.predictivemaintain.subscription.application.internal.commandservices.SubscriptionCommandServiceImpl;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.Invoice;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.Subscription;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.SubscriptionPlan;
import pe.edu.upc.predictivemaintain.subscription.domain.model.commands.ChangeSubscriptionPlanCommand;
import pe.edu.upc.predictivemaintain.subscription.domain.model.valueobjects.InvoiceStatus;
import pe.edu.upc.predictivemaintain.subscription.domain.model.valueobjects.Money;
import pe.edu.upc.predictivemaintain.subscription.domain.model.valueobjects.SubscriptionStatus;
import pe.edu.upc.predictivemaintain.subscription.support.InMemoryInvoiceRepository;
import pe.edu.upc.predictivemaintain.subscription.support.InMemorySubscriptionPlanRepository;
import pe.edu.upc.predictivemaintain.subscription.support.InMemorySubscriptionRepository;
import pe.edu.upc.predictivemaintain.subscription.support.StubCapacityReservationRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubscriptionPlanChangeTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-10T15:30:00Z");

    private InMemorySubscriptionRepository subscriptions;
    private InMemorySubscriptionPlanRepository plans;
    private StubCapacityReservationRepository reservations;
    private InMemoryInvoiceRepository invoices;
    private SubscriptionCommandServiceImpl service;

    private SubscriptionPlan basic;
    private SubscriptionPlan pro;

    @BeforeEach
    void setUp() {
        subscriptions = new InMemorySubscriptionRepository();
        plans = new InMemorySubscriptionPlanRepository();
        reservations = new StubCapacityReservationRepository();
        invoices = new InMemoryInvoiceRepository();
        service = new SubscriptionCommandServiceImpl(subscriptions, plans, reservations, invoices,
                Clock.fixed(NOW, ZoneOffset.UTC));

        basic = plans.save(SubscriptionPlan.create("Basic", 5, Money.of("29.00", "USD")));
        pro = plans.save(SubscriptionPlan.create("Pro", 20, Money.of("99.00", "USD")));
    }

    private Subscription subscribeTo(SubscriptionPlan plan) {
        return subscriptions.save(Subscription.start(TENANT, plan, NOW.minusSeconds(10 * 86_400),
                NOW.plusSeconds(20 * 86_400)));
    }

    // ---------------------------------------------------------------- US-17 escenario 1: ascenso

    @Test
    @DisplayName("US-17 - Un ascenso exitoso cambia el plan y el cupo, y emite una factura")
    void successfulUpgradeIssuesAnInvoice() {
        Subscription subscription = subscribeTo(basic);
        reservations.occupied = 3;

        Subscription changed = service.handle(new ChangeSubscriptionPlanCommand(TENANT, pro.getId()));

        assertThat(changed.getPlanId()).isEqualTo(pro.getId());
        assertThat(changed.getAssetLimit()).isEqualTo(20);
        assertThat(subscriptions.findCurrentByTenantId(TENANT).orElseThrow().getPlanId()).isEqualTo(pro.getId());

        assertThat(invoices.invoices).hasSize(1);
        Invoice invoice = invoices.invoices.get(0);
        assertThat(invoice.getTenantId()).isEqualTo(TENANT);
        assertThat(invoice.getSubscriptionId()).isEqualTo(subscription.getId());
        assertThat(invoice.getConcept()).isEqualTo("Plan change to Pro");
        assertThat(invoice.getTotal()).isEqualTo(Money.of("99.00", "USD"));
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.ISSUED);
        assertThat(invoice.getIssuedAt()).isEqualTo(NOW);
        assertThat(invoice.getNumber()).matches("INV-20261110-[0-9A-F]{8}");
    }

    @Test
    @DisplayName("US-17 - El cambio no toca el periodo de vigencia de la suscripción")
    void changingPlanKeepsTheValidityPeriod() {
        Subscription subscription = subscribeTo(basic);
        Instant startsAt = subscription.getStartsAt();
        Instant endsAt = subscription.getEndsAt();

        Subscription changed = service.handle(new ChangeSubscriptionPlanCommand(TENANT, pro.getId()));

        assertThat(changed.getStartsAt()).isEqualTo(startsAt);
        assertThat(changed.getEndsAt()).isEqualTo(endsAt);
        assertThat(changed.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    // ---------------------------------------------------------------- US-17 escenario 3: descenso bajo el uso

    @Test
    @DisplayName("US-17 - Un descenso por debajo de los activos en uso se rechaza con conflicto (409) y no cambia nada")
    void downgradeBelowCurrentUsageIsAConflict() {
        subscribeTo(pro);
        reservations.occupied = 8;                    // 8 assets in use, Basic allows 5

        assertThatThrownBy(() -> service.handle(new ChangeSubscriptionPlanCommand(TENANT, basic.getId())))
                .isInstanceOfSatisfying(DomainConflictException.class, ex -> {
                    assertThat(ex.getMessageKey()).isEqualTo("conflict.subscription.plan-below-usage");
                    assertThat(ex.getArguments()).containsExactly("8", "5");
                });

        Subscription unchanged = subscriptions.findCurrentByTenantId(TENANT).orElseThrow();
        assertThat(unchanged.getPlanId()).isEqualTo(pro.getId());
        assertThat(unchanged.getAssetLimit()).isEqualTo(20);
        assertThat(invoices.invoices).isEmpty();
    }

    @Test
    @DisplayName("US-17 - Un descenso a un plan cuyo límite iguala exactamente los activos en uso sí se permite")
    void downgradeToExactlyTheUsageIsAllowed() {
        subscribeTo(pro);
        reservations.occupied = 5;                    // Basic allows exactly 5

        Subscription changed = service.handle(new ChangeSubscriptionPlanCommand(TENANT, basic.getId()));

        assertThat(changed.getPlanId()).isEqualTo(basic.getId());
        assertThat(changed.getAssetLimit()).isEqualTo(5);
        assertThat(invoices.invoices).hasSize(1);
    }

    @Test
    @DisplayName("US-17 - Un activo de más sobre el límite (6 en uso, plan de 5) ya es conflicto")
    void oneAssetOverTheLimitIsAConflict() {
        subscribeTo(pro);
        reservations.occupied = 6;

        assertThatThrownBy(() -> service.handle(new ChangeSubscriptionPlanCommand(TENANT, basic.getId())))
                .isInstanceOf(DomainConflictException.class);
    }

    // ---------------------------------------------------------------- otros casos del cambio de plan

    @Test
    @DisplayName("US-17 - Pedir el plan que ya se tiene no cambia nada y no emite factura")
    void askingForTheCurrentPlanIsANoOp() {
        subscribeTo(basic);

        Subscription result = service.handle(new ChangeSubscriptionPlanCommand(TENANT, basic.getId()));

        assertThat(result.getPlanId()).isEqualTo(basic.getId());
        assertThat(invoices.invoices).isEmpty();
    }

    @Test
    @DisplayName("US-17 - Una suscripción que no está ACTIVE no puede cambiar de plan (403)")
    void aSuspendedSubscriptionCannotChangePlan() {
        subscribeTo(basic).suspend();

        assertThatThrownBy(() -> service.handle(new ChangeSubscriptionPlanCommand(TENANT, pro.getId())))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(SubscriptionError.SUBSCRIPTION_NOT_ACTIVE));
        assertThat(invoices.invoices).isEmpty();
    }

    @Test
    @DisplayName("US-17 - Un plan que no existe responde PLAN_NOT_FOUND (404)")
    void unknownPlanIsNotFound() {
        subscribeTo(basic);

        assertThatThrownBy(() -> service.handle(new ChangeSubscriptionPlanCommand(TENANT, UUID.randomUUID())))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(SubscriptionError.PLAN_NOT_FOUND));
        assertThat(invoices.invoices).isEmpty();
    }

    @Test
    @DisplayName("US-17 - Una empresa sin suscripción responde SUBSCRIPTION_NOT_FOUND (404)")
    void companyWithoutSubscription() {
        assertThatThrownBy(() -> service.handle(new ChangeSubscriptionPlanCommand(TENANT, pro.getId())))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(SubscriptionError.SUBSCRIPTION_NOT_FOUND));
    }

    @Test
    @DisplayName("US-17 - La factura conserva el importe del momento: cambiar de plan dos veces emite dos facturas distintas")
    void eachChangeIssuesItsOwnInvoice() {
        subscribeTo(basic);

        service.handle(new ChangeSubscriptionPlanCommand(TENANT, pro.getId()));
        service.handle(new ChangeSubscriptionPlanCommand(TENANT, basic.getId()));

        assertThat(invoices.invoices).extracting(Invoice::getConcept)
                .containsExactly("Plan change to Pro", "Plan change to Basic");
        assertThat(invoices.invoices).extracting(Invoice::getNumber).doesNotHaveDuplicates();
        assertThat(invoices.invoices.get(1).getTotal()).isEqualTo(Money.of("29.00", "USD"));
    }
}
