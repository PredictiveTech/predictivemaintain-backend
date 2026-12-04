package pe.edu.upc.predictivemaintain.notifications.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.notifications.application.internal.eventhandlers.SubscriptionExpiryNoticeJob;
import pe.edu.upc.predictivemaintain.notifications.application.internal.services.NotificationDispatcher;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.Subscription;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.SubscriptionPlan;
import pe.edu.upc.predictivemaintain.subscription.domain.model.valueobjects.Money;
import pe.edu.upc.predictivemaintain.subscription.interfaces.acl.SubscriptionContextFacade;
import pe.edu.upc.predictivemaintain.subscription.support.InMemorySubscriptionRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SubscriptionExpiryNoticeJobTest {

    private static final Instant NOW = Instant.parse("2026-11-10T14:00:00Z");

    private InMemorySubscriptionRepository subscriptions;
    private RecordingDispatcher dispatcher;
    private SubscriptionExpiryNoticeJob job;
    private SubscriptionPlan plan;

    @BeforeEach
    void setUp() {
        subscriptions = new InMemorySubscriptionRepository();
        dispatcher = new RecordingDispatcher();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        SubscriptionContextFacade facade = new SubscriptionContextFacade(null, null, null, subscriptions, clock);
        job = new SubscriptionExpiryNoticeJob(facade, dispatcher, clock);
        plan = SubscriptionPlan.create("Pro", 20, Money.of("99.00", "USD"));
    }

    private Subscription endingIn(Duration remaining) {
        return subscriptions.save(Subscription.start(UUID.randomUUID(), plan,
                NOW.minus(Duration.ofDays(23)), NOW.plus(remaining)));
    }

    // ---------------------------------------------------------------- US-19 escenario 1

    @Test
    @DisplayName("US-19 - Una suscripción que vence en 3 días y 5 horas se avisa con 4 días restantes (se redondea hacia arriba)")
    void warnsWithTheDaysLeftRoundedUp() {
        Subscription expiring = endingIn(Duration.ofDays(3).plusHours(5));

        job.run();

        assertThat(dispatcher.notices).singleElement().satisfies(notice -> {
            assertThat(notice.tenantId()).isEqualTo(expiring.getTenantId());
            assertThat(notice.subscriptionId()).isEqualTo(expiring.getId());
            assertThat(notice.endsAt()).isEqualTo(expiring.getEndsAt());
            assertThat(notice.daysLeft()).isEqualTo(4);
        });
    }

    @Test
    @DisplayName("US-19 - Con 23 horas restantes se avisa con 1 día")
    void lessThanADayIsOneDay() {
        endingIn(Duration.ofHours(23));

        job.run();

        assertThat(dispatcher.notices).extracting(Notice::daysLeft).containsExactly(1L);
    }

    @Test
    @DisplayName("US-19 - Consulta exactamente la ventana [ahora, ahora + 7 días]")
    void asksForTheSevenDayWindow() {
        job.run();

        assertThat(subscriptions.lastEndingFrom).isEqualTo(NOW);
        assertThat(subscriptions.lastEndingTo).isEqualTo(NOW.plus(Duration.ofDays(7)));
    }

    @Test
    @DisplayName("US-19 - La que vence exactamente en 7 días se avisa; la que vence en 7 días y 1 segundo todavía no")
    void theSevenDayBoundary() {
        Subscription onTheLimit = endingIn(Duration.ofDays(7));
        endingIn(Duration.ofDays(7).plusSeconds(1));

        job.run();

        assertThat(dispatcher.notices).extracting(Notice::subscriptionId).containsExactly(onTheLimit.getId());
        assertThat(dispatcher.notices.get(0).daysLeft()).isEqualTo(7);
    }

    @Test
    @DisplayName("US-19 - Una suscripción con 30 días de vigencia no genera aviso")
    void farFromExpiryIsNotNotified() {
        endingIn(Duration.ofDays(30));

        job.run();

        assertThat(dispatcher.notices).isEmpty();
    }

    @Test
    @DisplayName("US-19 - Una suscripción ya vencida no genera aviso de 'vence pronto'")
    void alreadyExpiredIsNotNotified() {
        endingIn(Duration.ZERO);
        endingIn(Duration.ofDays(-2));

        job.run();

        assertThat(dispatcher.notices).isEmpty();
    }

    @Test
    @DisplayName("US-19 - Una suscripción suspendida o cancelada no se avisa aunque venza pronto")
    void onlyActiveSubscriptionsAreNotified() {
        endingIn(Duration.ofDays(2)).suspend();
        endingIn(Duration.ofDays(3)).cancel();
        Subscription active = endingIn(Duration.ofDays(4));

        job.run();

        assertThat(dispatcher.notices).extracting(Notice::subscriptionId).containsExactly(active.getId());
    }

    @Test
    @DisplayName("US-19 - Cada suscripción por vencer genera su propio aviso")
    void everyExpiringSubscriptionIsNotified() {
        Subscription first = endingIn(Duration.ofDays(1));
        Subscription second = endingIn(Duration.ofDays(6));

        job.run();

        assertThat(dispatcher.notices).extracting(Notice::subscriptionId)
                .containsExactlyInAnyOrder(first.getId(), second.getId());
    }

    @Test
    @DisplayName("US-19 - Si el aviso de una empresa falla, el resto igual se notifica y el job no lanza la excepción")
    void oneFailureDoesNotStopTheOthers() {
        Subscription broken = endingIn(Duration.ofDays(1));
        Subscription healthy = endingIn(Duration.ofDays(2));
        dispatcher.failFor = broken.getId();

        job.run();

        assertThat(dispatcher.notices).extracting(Notice::subscriptionId).containsExactly(healthy.getId());
        assertThat(dispatcher.attempts).isEqualTo(2);
    }

    @Test
    @DisplayName("US-19 - Sin suscripciones por vencer no se notifica a nadie")
    void nothingToNotify() {
        job.run();

        assertThat(dispatcher.attempts).isZero();
    }

    // ---------------------------------------------------------------- test double

    private record Notice(UUID tenantId, UUID subscriptionId, Instant endsAt, long daysLeft) {
    }

    /**
     * The real dispatcher talks to push, mail and several repositories. The job only needs to hand it the
     * facts, so this subclass keeps them (the dispatcher's own dependencies are never touched).
     */
    private static class RecordingDispatcher extends NotificationDispatcher {
        final List<Notice> notices = new ArrayList<>();
        int attempts;
        UUID failFor;

        RecordingDispatcher() {
            super(null, null, null, null, null, null, null, null, null, "es");
        }

        @Override
        public void notifySubscriptionExpiring(UUID tenantId, UUID subscriptionId, Instant endsAt, long daysLeft) {
            attempts++;
            if (subscriptionId.equals(failFor)) {
                throw new IllegalStateException("mail server down");
            }
            notices.add(new Notice(tenantId, subscriptionId, endsAt, daysLeft));
        }
    }
}
