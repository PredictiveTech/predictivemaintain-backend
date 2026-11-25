package pe.edu.upc.predictivemaintain.maintenance.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.maintenance.application.commandservices.SyncResult;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.SyncOperationRecord;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.WorkOrder;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.SyncOperation;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.SyncOperationType;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.SyncOutcome;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.WorkOrderStatus;
import pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld.MANAGER;
import static pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld.OTHER_TECHNICIAN;
import static pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld.SERVER_NOW;
import static pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld.TECHNICIAN;
import static pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld.TENANT;

/** US-28 - what the server decides about ONE offline action (the clock translation is tested elsewhere). */
class SyncOperationProcessorTest {

    private static final Instant ASSIGNED_AT = SERVER_NOW.minus(Duration.ofHours(3));
    private static final Instant ACTED_AT = SERVER_NOW.minus(Duration.ofHours(1));

    private SyncTestWorld world;

    @BeforeEach
    void setUp() {
        world = new SyncTestWorld();
    }

    private SyncResult.Item process(SyncOperation operation, Instant actionTime) {
        return world.processor.process(TENANT, TECHNICIAN, operation, actionTime, SERVER_NOW);
    }

    // ---------------------------------------------------------------- APPLIED

    @Test
    @DisplayName("US-28 - APPLIED: un START sobre una orden asignada la pone en curso con la hora en que actuó el técnico")
    void startIsApplied() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);

        SyncResult.Item item = process(SyncTestWorld.start(order, ACTED_AT), ACTED_AT);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.APPLIED);
        assertThat(item.messageKey()).isEqualTo("sync.applied");
        assertThat(item.workOrderStatus()).isEqualTo(WorkOrderStatus.IN_PROGRESS);
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.IN_PROGRESS);
        // The history shows when the technician acted, not when the phone got a connection.
        assertThat(world.workOrders.findHistory(TENANT, order.getId()).getLast().changedAt()).isEqualTo(ACTED_AT);
    }

    @Test
    @DisplayName("US-28 - APPLIED: un COMPLETE con resumen cierra la orden en curso")
    void completeIsApplied() {
        WorkOrder order = world.startedOrder(ASSIGNED_AT.plusSeconds(600));

        SyncResult.Item item = process(SyncTestWorld.complete(order, ACTED_AT, "Replaced the bearing"), ACTED_AT);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.APPLIED);
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.COMPLETED);
        assertThat(order.getSummary()).isEqualTo("Replaced the bearing");
        assertThat(order.getCompletedAt()).isEqualTo(ACTED_AT);
    }

    @Test
    @DisplayName("US-28 - Todo resultado se registra con su hora de acción y de proceso")
    void everyDecisionIsRecorded() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        SyncOperation operation = SyncTestWorld.start(order, ACTED_AT);

        process(operation, ACTED_AT);

        assertThat(world.syncRecords.records).singleElement().satisfies(record -> {
            assertThat(record.operationId()).isEqualTo(operation.operationId());
            assertThat(record.workOrderId()).isEqualTo(order.getId());
            assertThat(record.type()).isEqualTo(SyncOperationType.START);
            assertThat(record.outcome()).isEqualTo(SyncOutcome.APPLIED);
            assertThat(record.actionTime()).isEqualTo(ACTED_AT);
            assertThat(record.processedAt()).isEqualTo(SERVER_NOW);
        });
    }

    @Test
    @DisplayName("US-28 - Si el servidor cambió exactamente en el mismo instante no hay conflicto: la acción se aplica")
    void aTieWithTheServerChangeIsApplied() {
        WorkOrder order = world.assignedOrder(ACTED_AT);              // server's last change == technician's action

        SyncResult.Item item = process(SyncTestWorld.start(order, ACTED_AT), ACTED_AT);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.APPLIED);
    }

    // ---------------------------------------------------------------- ALREADY_APPLIED

    @Test
    @DisplayName("US-28 - ALREADY_APPLIED: reenviar la misma operación (operationId) no la aplica dos veces")
    void resendingTheSameOperationDoesNotApplyItTwice() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        SyncOperation operation = SyncTestWorld.start(order, ACTED_AT);
        process(operation, ACTED_AT);
        int historyAfterFirst = world.workOrders.findHistory(TENANT, order.getId()).size();

        SyncResult.Item retry = process(operation, ACTED_AT);

        assertThat(retry.outcome()).isEqualTo(SyncOutcome.ALREADY_APPLIED);
        assertThat(retry.messageKey()).isEqualTo("sync.duplicate");
        assertThat(retry.messageArgs()).containsExactly("APPLIED");          // tells what happened the first time
        assertThat(world.workOrders.findHistory(TENANT, order.getId())).hasSize(historyAfterFirst);
        assertThat(world.syncRecords.records).hasSize(1);
        assertThat(retry.workOrderStatus()).isEqualTo(WorkOrderStatus.IN_PROGRESS);   // current state, to refresh the app
    }

    @Test
    @DisplayName("US-28 - ALREADY_APPLIED: reenviar una acción que fue rechazada responde con el resultado de la primera vez")
    void resendingARejectedOperationReportsTheFirstOutcome() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        SyncOperation tooOld = SyncTestWorld.start(order, SERVER_NOW.minus(Duration.ofDays(20)));
        process(tooOld, tooOld.performedAt());

        SyncResult.Item retry = process(tooOld, tooOld.performedAt());

        assertThat(retry.outcome()).isEqualTo(SyncOutcome.ALREADY_APPLIED);
        assertThat(retry.messageArgs()).containsExactly("REJECTED");
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.ASSIGNED);
    }

    @Test
    @DisplayName("US-28 - ALREADY_APPLIED: un START sobre una orden que ya está en curso no cambia nada")
    void startOnAnOrderAlreadyInProgress() {
        WorkOrder order = world.startedOrder(ASSIGNED_AT.plusSeconds(600));
        int history = world.workOrders.findHistory(TENANT, order.getId()).size();

        SyncResult.Item item = process(SyncTestWorld.start(order, ACTED_AT), ACTED_AT);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.ALREADY_APPLIED);
        assertThat(item.messageKey()).isEqualTo("sync.already-in-state");
        assertThat(item.messageArgs()).containsExactly("IN_PROGRESS");
        assertThat(world.workOrders.findHistory(TENANT, order.getId())).hasSize(history);
    }

    @Test
    @DisplayName("US-28 - ALREADY_APPLIED: un COMPLETE sobre una orden ya completada no cambia nada")
    void completeOnAnOrderAlreadyCompleted() {
        WorkOrder order = world.startedOrder(ASSIGNED_AT.plusSeconds(600));
        order.complete("Done on the server", TECHNICIAN, ACTED_AT.minusSeconds(1800));
        world.workOrders.store(order);

        SyncResult.Item item = process(SyncTestWorld.complete(order, ACTED_AT, "My own summary"), ACTED_AT);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.ALREADY_APPLIED);
        assertThat(order.getSummary()).isEqualTo("Done on the server");           // not overwritten
    }

    // ---------------------------------------------------------------- SUPERSEDED

    @Test
    @DisplayName("US-28 - SUPERSEDED: si el servidor cambió la orden después de la acción, gana el registro más reciente")
    void aMoreRecentServerChangeWins() {
        // The manager reassigned the order at 14:30; the technician had pressed START offline at 14:00.
        Instant reassignedAt = Instant.parse("2026-10-05T14:30:00Z");
        Instant technicianActed = Instant.parse("2026-10-05T14:00:00Z");
        WorkOrder order = world.assignedOrder(reassignedAt);

        SyncResult.Item item = process(SyncTestWorld.start(order, technicianActed), technicianActed);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.SUPERSEDED);
        assertThat(item.messageKey()).isEqualTo("sync.superseded-newer");
        assertThat(item.messageArgs()).containsExactly("ASSIGNED", reassignedAt);
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.ASSIGNED);        // the server's version is kept
        assertThat(item.workOrderStatus()).isEqualTo(WorkOrderStatus.ASSIGNED);
    }

    @Test
    @DisplayName("US-28 - SUPERSEDED: un COMPLETE sobre una orden que nunca se inició no lo permite la máquina de estados")
    void completeOnAnOrderThatWasNeverStarted() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);

        SyncResult.Item item = process(SyncTestWorld.complete(order, ACTED_AT, "Fixed it"), ACTED_AT);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.SUPERSEDED);
        assertThat(item.messageKey()).isEqualTo("sync.superseded-state");
        assertThat(item.messageArgs()).containsExactly("ASSIGNED", "COMPLETE");
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.ASSIGNED);
    }

    @Test
    @DisplayName("US-28 - SUPERSEDED: un START sobre una orden que el servidor ya canceló no se aplica")
    void startOnACancelledOrder() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        order.cancel("Alert was a false positive", MANAGER, ASSIGNED_AT.plusSeconds(60));   // long before the action
        world.workOrders.store(order);

        SyncResult.Item item = process(SyncTestWorld.start(order, ACTED_AT), ACTED_AT);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.SUPERSEDED);
        assertThat(item.messageKey()).isEqualTo("sync.superseded-state");
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.CANCELLED);
    }

    // ---------------------------------------------------------------- REJECTED

    @Test
    @DisplayName("US-28 - REJECTED: una acción de hace más de 14 días no se acepta")
    void anActionOlderThan14DaysIsRejected() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT.minus(Duration.ofDays(30)));
        Instant fifteenDaysAgo = SERVER_NOW.minus(Duration.ofDays(15));

        SyncResult.Item item = process(SyncTestWorld.start(order, fifteenDaysAgo), fifteenDaysAgo);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.REJECTED);
        assertThat(item.messageKey()).isEqualTo("sync.rejected-too-old");
        assertThat(item.messageArgs()).containsExactly(14L);
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.ASSIGNED);
    }

    @Test
    @DisplayName("US-28 - REJECTED: 14 días y 1 segundo se rechaza; exactamente 14 días todavía se aplica")
    void theFourteenDayLimitIsInclusive() {
        WorkOrder order = world.assignedOrder(SERVER_NOW.minus(Duration.ofDays(20)));
        Instant justTooOld = SERVER_NOW.minus(Duration.ofDays(14)).minusSeconds(1);
        Instant exactlyAtTheLimit = SERVER_NOW.minus(Duration.ofDays(14));

        assertThat(process(SyncTestWorld.start(order, justTooOld), justTooOld).outcome())
                .isEqualTo(SyncOutcome.REJECTED);
        assertThat(process(SyncTestWorld.start(order, exactlyAtTheLimit), exactlyAtTheLimit).outcome())
                .isEqualTo(SyncOutcome.APPLIED);
    }

    @Test
    @DisplayName("US-28 - REJECTED: una orden que no existe no revela nada (sin estado ni versión)")
    void unknownOrderIsRejected() {
        SyncOperation operation = new SyncOperation(UUID.randomUUID(), UUID.randomUUID(),
                SyncOperationType.START, ACTED_AT, null);

        SyncResult.Item item = process(operation, ACTED_AT);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.REJECTED);
        assertThat(item.messageKey()).isEqualTo("sync.rejected-not-found");
        assertThat(item.workOrderStatus()).isNull();
        assertThat(item.workOrderVersion()).isNull();
    }

    @Test
    @DisplayName("US-28 - REJECTED: una orden de otro técnico se rechaza y la respuesta no filtra su estado")
    void orderAssignedToSomeoneElseIsRejected() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);

        SyncResult.Item item = world.processor.process(TENANT, OTHER_TECHNICIAN,
                SyncTestWorld.start(order, ACTED_AT), ACTED_AT, SERVER_NOW);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.REJECTED);
        assertThat(item.messageKey()).isEqualTo("sync.rejected-not-assigned");
        assertThat(item.workOrderStatus()).isNull();
        assertThat(item.workOrderVersion()).isNull();
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.ASSIGNED);
    }

    @Test
    @DisplayName("US-28 - REJECTED: una orden de otra empresa se trata como inexistente")
    void orderOfAnotherTenantIsRejectedAsNotFound() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);

        SyncResult.Item item = world.processor.process(UUID.randomUUID(), TECHNICIAN,
                SyncTestWorld.start(order, ACTED_AT), ACTED_AT, SERVER_NOW);

        assertThat(item.outcome()).isEqualTo(SyncOutcome.REJECTED);
        assertThat(item.messageKey()).isEqualTo("sync.rejected-not-found");
    }

    @Test
    @DisplayName("US-28 - REJECTED: un COMPLETE sin resumen se rechaza con el motivo de validación y la orden sigue en curso")
    void completeWithoutSummaryIsRejected() {
        WorkOrder order = world.startedOrder(ASSIGNED_AT.plusSeconds(600));

        SyncResult.Item blank = process(SyncTestWorld.complete(order, ACTED_AT, "   "), ACTED_AT);
        SyncResult.Item missing = process(SyncTestWorld.complete(order, ACTED_AT, null), ACTED_AT);

        for (SyncResult.Item item : new SyncResult.Item[]{blank, missing}) {
            assertThat(item.outcome()).isEqualTo(SyncOutcome.REJECTED);
            assertThat(item.messageKey()).isEqualTo("validation.work-order.summary-required");
        }
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.IN_PROGRESS);
    }

    @Test
    @DisplayName("US-28 - Una operación rechazada también se recuerda, para que el reenvío sea idempotente")
    void rejectionsAreRemembered() {
        WorkOrder order = world.startedOrder(ASSIGNED_AT.plusSeconds(600));
        SyncOperation withoutSummary = SyncTestWorld.complete(order, ACTED_AT, "");

        assertThat(process(withoutSummary, ACTED_AT).outcome()).isEqualTo(SyncOutcome.REJECTED);

        assertThat(world.syncRecords.records).extracting(SyncOperationRecord::outcome)
                .containsExactly(SyncOutcome.REJECTED);
        assertThat(process(withoutSummary, ACTED_AT).outcome()).isEqualTo(SyncOutcome.ALREADY_APPLIED);
    }
}
