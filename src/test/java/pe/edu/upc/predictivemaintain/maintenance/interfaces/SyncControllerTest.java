package pe.edu.upc.predictivemaintain.maintenance.interfaces;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import pe.edu.upc.predictivemaintain.iam.domain.model.valueobjects.RoleName;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.WorkOrder;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.WorkOrderStatus;
import pe.edu.upc.predictivemaintain.maintenance.interfaces.rest.SyncController;
import pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld;
import pe.edu.upc.predictivemaintain.support.MockMvcSupport;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld.SERVER_NOW;

/** POST /api/v1/sync/work-orders with the real sync services behind it. */
class SyncControllerTest {

    private static final Instant ASSIGNED_AT = SERVER_NOW.minus(Duration.ofHours(6));

    private SyncTestWorld world;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        world = new SyncTestWorld();
        mvc = MockMvcSupport.standalone(new SyncController(world.service, MockMvcSupport.messageSource()));
        // The authenticated technician is the one the work orders are assigned to.
        MockMvcSupport.signIn(SyncTestWorld.TECHNICIAN, SyncTestWorld.TENANT, RoleName.TECHNICIAN);
    }

    @AfterEach
    void tearDown() {
        MockMvcSupport.signOut();
    }

    private static String body(Instant deviceSentAt, String... operations) {
        return "{\"deviceSentAt\":\"" + deviceSentAt + "\",\"operations\":[" + String.join(",", operations) + "]}";
    }

    private static String operation(UUID operationId, WorkOrder order, String type, Instant performedAt,
                                    String summary) {
        return "{\"operationId\":\"" + operationId + "\",\"workOrderId\":\"" + order.getId() + "\",\"type\":\""
                + type + "\",\"performedAt\":\"" + performedAt + "\""
                + (summary == null ? "" : ",\"summary\":\"" + summary + "\"") + "}";
    }

    @Test
    @DisplayName("US-28 - Responde siempre 200 y cada acción trae su resultado, su mensaje y el estado actual de la orden")
    void eachActionGetsItsOwnOutcome() throws Exception {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        UUID startId = UUID.randomUUID();
        UUID oldId = UUID.randomUUID();
        String payload = body(SERVER_NOW,
                operation(startId, order, "START", SERVER_NOW.minus(Duration.ofHours(2)), null),
                operation(oldId, order, "START", SERVER_NOW.minus(Duration.ofDays(30)), null));

        mvc.perform(post("/api/v1/sync/work-orders").accept(MediaType.APPLICATION_JSON)
                        .header("Accept-Language", "en")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clockOffsetSeconds").value(0))
                .andExpect(jsonPath("$.results.length()").value(2))
                // the 30-day-old action sorts first (oldest first) and is rejected
                .andExpect(jsonPath("$.results[0].operationId").value(oldId.toString()))
                .andExpect(jsonPath("$.results[0].outcome").value("REJECTED"))
                .andExpect(jsonPath("$.results[0].message").value("The action is older than 14 days and was not accepted"))
                .andExpect(jsonPath("$.results[1].operationId").value(startId.toString()))
                .andExpect(jsonPath("$.results[1].outcome").value("APPLIED"))
                .andExpect(jsonPath("$.results[1].message").value("Applied"))
                .andExpect(jsonPath("$.results[1].workOrderStatus").value("IN_PROGRESS"));

        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.IN_PROGRESS);
    }

    @Test
    @DisplayName("US-28 - El mensaje sigue el idioma del Accept-Language (español)")
    void messageIsTranslated() throws Exception {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        String payload = body(SERVER_NOW,
                operation(UUID.randomUUID(), order, "START", SERVER_NOW.minus(Duration.ofDays(30)), null));

        mvc.perform(post("/api/v1/sync/work-orders").accept(MediaType.APPLICATION_JSON)
                        .header("Accept-Language", "es")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].message").value(org.hamcrest.Matchers.containsString("14")))
                .andExpect(jsonPath("$.results[0].message").value(
                        org.hamcrest.Matchers.not("The action is older than 14 days and was not accepted")));
    }

    @Test
    @DisplayName("US-28 - SUPERSEDED viaja por HTTP con el mensaje que se le muestra al técnico")
    void supersededIsReportedWithAMessage() throws Exception {
        WorkOrder order = world.assignedOrder(SERVER_NOW.minus(Duration.ofMinutes(30)));
        String payload = body(SERVER_NOW,
                operation(UUID.randomUUID(), order, "COMPLETE", SERVER_NOW.minus(Duration.ofHours(1)), "Fixed"));

        mvc.perform(post("/api/v1/sync/work-orders").accept(MediaType.APPLICATION_JSON)
                        .header("Accept-Language", "en")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].outcome").value("SUPERSEDED"))
                .andExpect(jsonPath("$.results[0].message").value(
                        org.hamcrest.Matchers.containsString("The more recent record was kept")))
                .andExpect(jsonPath("$.results[0].workOrderStatus").value("ASSIGNED"));
    }

    @Test
    @DisplayName("US-28 - Un reloj del teléfono desfasado más de 24 horas responde 400 y no aplica nada")
    void clockSkewIsABadRequest() throws Exception {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        String payload = body(SERVER_NOW.minus(Duration.ofHours(30)),
                operation(UUID.randomUUID(), order, "START", SERVER_NOW.minus(Duration.ofHours(2)), null));

        mvc.perform(post("/api/v1/sync/work-orders").accept(MediaType.APPLICATION_JSON)
                        .header("Accept-Language", "en")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("more than 24 hours")));

        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.ASSIGNED);
    }

    @Test
    @DisplayName("US-28 - Un lote sin operaciones o sin deviceSentAt responde 400")
    void invalidBodiesAreRejected() throws Exception {
        mvc.perform(post("/api/v1/sync/work-orders").accept(MediaType.APPLICATION_JSON)
                        .contentType(MediaType.APPLICATION_JSON).content(body(SERVER_NOW)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/sync/work-orders").accept(MediaType.APPLICATION_JSON)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"operations\":[]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("US-28 - Un tipo de operación desconocido (ni START ni COMPLETE) responde 400")
    void unknownOperationTypeIsABadRequest() throws Exception {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        String payload = body(SERVER_NOW, operation(UUID.randomUUID(), order, "CANCEL", SERVER_NOW.minusSeconds(60), null));

        mvc.perform(post("/api/v1/sync/work-orders").accept(MediaType.APPLICATION_JSON)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isBadRequest());
    }
}
