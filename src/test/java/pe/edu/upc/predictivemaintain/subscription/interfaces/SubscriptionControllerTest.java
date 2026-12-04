package pe.edu.upc.predictivemaintain.subscription.interfaces;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import pe.edu.upc.predictivemaintain.iam.domain.model.valueobjects.RoleName;
import pe.edu.upc.predictivemaintain.subscription.application.internal.commandservices.SubscriptionCommandServiceImpl;
import pe.edu.upc.predictivemaintain.subscription.application.internal.queryservices.SubscriptionQueryServiceImpl;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.Subscription;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.SubscriptionPlan;
import pe.edu.upc.predictivemaintain.subscription.domain.model.valueobjects.Money;
import pe.edu.upc.predictivemaintain.subscription.interfaces.rest.SubscriptionController;
import pe.edu.upc.predictivemaintain.subscription.support.InMemoryInvoiceRepository;
import pe.edu.upc.predictivemaintain.subscription.support.InMemorySubscriptionPlanRepository;
import pe.edu.upc.predictivemaintain.subscription.support.InMemorySubscriptionRepository;
import pe.edu.upc.predictivemaintain.subscription.support.StubCapacityReservationRepository;
import pe.edu.upc.predictivemaintain.support.MockMvcSupport;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The subscription endpoints with the REAL services behind them (only the persistence is in memory). */
class SubscriptionControllerTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-10T15:30:00Z");

    private InMemoryInvoiceRepository invoices;
    private StubCapacityReservationRepository reservations;
    private SubscriptionPlan basic;
    private SubscriptionPlan pro;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        InMemorySubscriptionRepository subscriptions = new InMemorySubscriptionRepository();
        InMemorySubscriptionPlanRepository plans = new InMemorySubscriptionPlanRepository();
        reservations = new StubCapacityReservationRepository();
        invoices = new InMemoryInvoiceRepository();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        basic = plans.save(SubscriptionPlan.create("Basic", 10, Money.of("29.00", "USD")));
        pro = plans.save(SubscriptionPlan.create("Pro", 50, Money.of("99.00", "USD")));
        subscriptions.save(Subscription.start(TENANT, basic, NOW.minusSeconds(86_400), NOW.plusSeconds(20 * 86_400)));

        mvc = MockMvcSupport.standalone(new SubscriptionController(
                new SubscriptionCommandServiceImpl(subscriptions, plans, reservations, invoices, clock),
                new SubscriptionQueryServiceImpl(subscriptions, plans, reservations, invoices, clock)));
        MockMvcSupport.signIn(TENANT, RoleName.MAINTENANCE_MANAGER);
    }

    @AfterEach
    void tearDown() {
        MockMvcSupport.signOut();
    }

    @Test
    @DisplayName("US-17 - PUT /subscription/plan con un ascenso responde 200 con el plan nuevo y emite una factura")
    void upgradeReturns200AndIssuesAnInvoice() throws Exception {
        reservations.occupied = 4;

        mvc.perform(put("/api/v1/subscription/plan").accept(MediaType.APPLICATION_JSON)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planId\":\"" + pro.getId() + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan.name").value("Pro"))
                .andExpect(jsonPath("$.capacity.limit").value(50))
                .andExpect(jsonPath("$.capacity.used").value(4));

        assertThat(invoices.invoices).hasSize(1);
    }

    @Test
    @DisplayName("US-17 - PUT /subscription/plan con un descenso por debajo del uso responde 409 y explica los números")
    void downgradeBelowUsageReturns409() throws Exception {
        // Move to Pro first, then try to go back to Basic (10) while 25 assets are in use.
        reservations.occupied = 4;
        mvc.perform(put("/api/v1/subscription/plan").accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON).content("{\"planId\":\"" + pro.getId() + "\"}"));
        reservations.occupied = 25;
        int invoicesBefore = invoices.invoices.size();

        mvc.perform(put("/api/v1/subscription/plan").accept(MediaType.APPLICATION_JSON)
                        .header("Accept-Language", "en")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planId\":\"" + basic.getId() + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.detail").value(
                        "You have 25 assets in use and the selected plan allows only 10. "
                                + "Deactivate assets before reducing the plan"));

        assertThat(invoices.invoices).hasSize(invoicesBefore);
        mvc.perform(get("/api/v1/subscription").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.plan.name").value("Pro"));
    }

    @Test
    @DisplayName("US-17 - PUT /subscription/plan sin planId responde 400")
    void missingPlanIdIsABadRequest() throws Exception {
        mvc.perform(put("/api/v1/subscription/plan").accept(MediaType.APPLICATION_JSON)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("US-18 - GET /subscription: capacity.nearLimit pasa de false (8 de 10) a true (9 de 10)")
    void nearLimitFlipsAt90Percent() throws Exception {
        reservations.occupied = 8;
        mvc.perform(get("/api/v1/subscription").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capacity.used").value(8))
                .andExpect(jsonPath("$.capacity.usagePercent").value(80.0))
                .andExpect(jsonPath("$.capacity.nearLimit").value(false));

        reservations.occupied = 9;
        mvc.perform(get("/api/v1/subscription").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.capacity.usagePercent").value(90.0))
                .andExpect(jsonPath("$.capacity.nearLimit").value(true));
    }

    @Test
    @DisplayName("US-19 - GET /subscription con 20 días restantes: expiresSoon false y monitoringAllowed true")
    void panelOfAHealthySubscription() throws Exception {
        mvc.perform(get("/api/v1/subscription").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.expiry.daysRemaining").value(20))
                .andExpect(jsonPath("$.expiry.expiresSoon").value(false))
                .andExpect(jsonPath("$.expiry.expired").value(false))
                .andExpect(jsonPath("$.monitoringAllowed").value(true));
    }
}
