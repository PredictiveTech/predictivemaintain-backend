package pe.edu.upc.predictivemaintain.maintenance.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.maintenance.application.commandservices.SyncResult;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.WorkOrder;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.SyncOperation;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.SyncWorkOrdersCommand;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.SyncOperationType;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.SyncOutcome;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.WorkOrderStatus;
import pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld;
import pe.edu.upc.predictivemaintain.shared.domain.exceptions.DomainValidationException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld.SERVER_NOW;
import static pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld.TECHNICIAN;
import static pe.edu.upc.predictivemaintain.maintenance.support.SyncTestWorld.TENANT;

/** US-28 - a whole batch: clock translation, ordering and the four outcomes together. */
class SyncBatchTest {

    private static final Instant ASSIGNED_AT = SERVER_NOW.minus(Duration.ofHours(6));

    private SyncTestWorld world;

    @BeforeEach
    void setUp() {
        world = new SyncTestWorld();
    }

    private SyncResult sync(Instant deviceSentAt, SyncOperation... operations) {
        return world.service.handle(new SyncWorkOrdersCommand(TENANT, TECHNICIAN, deviceSentAt, List.of(operations)));
    }

    @Test
    @DisplayName("US-28 - Las acciones se procesan de la más antigua a la más reciente, aunque el teléfono las envíe al revés")
    void actionsAreAppliedOldestFirst() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        SyncOperation start = SyncTestWorld.start(order, SERVER_NOW.minus(Duration.ofHours(3)));
        SyncOperation complete = SyncTestWorld.complete(order, SERVER_NOW.minus(Duration.ofHours(1)), "Replaced seal");

        SyncResult result = sync(SERVER_NOW, complete, start);                 // sent in the wrong order

        assertThat(result.items()).extracting(SyncResult.Item::operationId)
                .containsExactly(start.operationId(), complete.operationId());
        assertThat(result.items()).extracting(SyncResult.Item::outcome)
                .containsExactly(SyncOutcome.APPLIED, SyncOutcome.APPLIED);
        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.COMPLETED);
    }

    @Test
    @DisplayName("US-28 - Acciones con la misma hora conservan el orden en que la app las envió")
    void sameTimeKeepsTheSentOrder() {
        WorkOrder first = world.assignedOrder(ASSIGNED_AT);
        WorkOrder second = world.assignedOrder(ASSIGNED_AT);
        Instant sameTime = SERVER_NOW.minus(Duration.ofHours(2));
        SyncOperation startFirst = SyncTestWorld.start(first, sameTime);
        SyncOperation startSecond = SyncTestWorld.start(second, sameTime);

        SyncResult result = sync(SERVER_NOW, startSecond, startFirst);

        assertThat(result.items()).extracting(SyncResult.Item::operationId)
                .containsExactly(startSecond.operationId(), startFirst.operationId());
    }

    @Test
    @DisplayName("US-28 - Un lote mixto devuelve los cuatro resultados, cada uno con su operationId")
    void allFourOutcomesInOneBatch() {
        WorkOrder toStart = world.assignedOrder(ASSIGNED_AT);
        WorkOrder inProgress = world.startedOrder(ASSIGNED_AT.plusSeconds(600));
        WorkOrder reassigned = world.assignedOrder(SERVER_NOW.minus(Duration.ofMinutes(30)));   // server is newer
        SyncOperation applied = SyncTestWorld.start(toStart, SERVER_NOW.minus(Duration.ofHours(4)));
        SyncOperation already = SyncTestWorld.start(inProgress, SERVER_NOW.minus(Duration.ofHours(3)));
        SyncOperation superseded = SyncTestWorld.start(reassigned, SERVER_NOW.minus(Duration.ofHours(2)));
        SyncOperation rejected = SyncTestWorld.start(toStart, SERVER_NOW.minus(Duration.ofDays(20)));

        SyncResult result = sync(SERVER_NOW, applied, already, superseded, rejected);

        assertThat(result.items()).hasSize(4);
        assertThat(outcomeOf(result, applied)).isEqualTo(SyncOutcome.APPLIED);
        assertThat(outcomeOf(result, already)).isEqualTo(SyncOutcome.ALREADY_APPLIED);
        assertThat(outcomeOf(result, superseded)).isEqualTo(SyncOutcome.SUPERSEDED);
        assertThat(outcomeOf(result, rejected)).isEqualTo(SyncOutcome.REJECTED);
    }

    @Test
    @DisplayName("US-28 - Una acción rechazada o desplazada no impide que se apliquen las demás del lote")
    void oneFailureDoesNotBlockTheRest() {
        WorkOrder good = world.assignedOrder(ASSIGNED_AT);
        SyncOperation unknownOrder = new SyncOperation(UUID.randomUUID(), UUID.randomUUID(),
                SyncOperationType.START,
                SERVER_NOW.minus(Duration.ofHours(5)), null);
        SyncOperation fine = SyncTestWorld.start(good, SERVER_NOW.minus(Duration.ofHours(4)));

        SyncResult result = sync(SERVER_NOW, unknownOrder, fine);

        assertThat(outcomeOf(result, unknownOrder)).isEqualTo(SyncOutcome.REJECTED);
        assertThat(outcomeOf(result, fine)).isEqualTo(SyncOutcome.APPLIED);
        assertThat(good.getStatus()).isEqualTo(WorkOrderStatus.IN_PROGRESS);
    }

    @Test
    @DisplayName("US-28 - Reenviar el lote completo es seguro: todo responde ALREADY_APPLIED y nada se aplica dos veces")
    void resendingTheWholeBatchIsSafe() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        SyncOperation start = SyncTestWorld.start(order, SERVER_NOW.minus(Duration.ofHours(3)));
        SyncOperation complete = SyncTestWorld.complete(order, SERVER_NOW.minus(Duration.ofHours(1)), "Done");
        sync(SERVER_NOW, start, complete);
        int history = world.workOrders.findHistory(TENANT, order.getId()).size();

        SyncResult retry = sync(SERVER_NOW, start, complete);

        assertThat(retry.items()).extracting(SyncResult.Item::outcome)
                .containsOnly(SyncOutcome.ALREADY_APPLIED);
        assertThat(world.workOrders.findHistory(TENANT, order.getId())).hasSize(history);
    }

    // ---------------------------------------------------------------- reloj del dispositivo

    @Test
    @DisplayName("US-28 - La respuesta informa la hora del servidor y el desfase del reloj del teléfono")
    void responseReportsServerTimeAndOffset() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        Instant deviceClock = SERVER_NOW.minus(Duration.ofMinutes(10));        // the phone is 10 minutes behind

        SyncResult result = sync(deviceClock, SyncTestWorld.start(order, deviceClock.minus(Duration.ofHours(1))));

        assertThat(result.serverTime()).isEqualTo(SERVER_NOW);
        assertThat(result.clockOffsetSeconds()).isEqualTo(600);
    }

    @Test
    @DisplayName("US-28 - Las horas del lote se traducen al reloj del servidor antes de decidir (teléfono atrasado 10 min)")
    void deviceTimesAreTranslatedToServerTime() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        Instant deviceClock = SERVER_NOW.minus(Duration.ofMinutes(10));
        Instant performedOnDevice = deviceClock.minus(Duration.ofHours(1));

        sync(deviceClock, SyncTestWorld.start(order, performedOnDevice));

        // 10 minutes behind: the real time of the action is the device time + 10 minutes.
        assertThat(world.workOrders.findHistory(TENANT, order.getId()).getLast().changedAt())
                .isEqualTo(performedOnDevice.plus(Duration.ofMinutes(10)));
        assertThat(world.syncRecords.records.get(0).actionTime()).isEqualTo(performedOnDevice.plusSeconds(600));
    }

    @Test
    @DisplayName("US-28 - La traducción del reloj puede salvar una acción del límite de 14 días")
    void clockTranslationCanKeepAnActionInsideTheFourteenDays() {
        WorkOrder order = world.assignedOrder(SERVER_NOW.minus(Duration.ofDays(20)));
        Instant deviceClock = SERVER_NOW.minus(Duration.ofHours(1));          // the phone is 1 hour behind
        // Read on the device, the action is 14 days and 30 minutes old: over the limit. But the phone runs 1 hour
        // behind, so by the server's clock it happened 13 days and 23 hours ago: inside the limit.
        Instant performedOnDevice = SERVER_NOW.minus(Duration.ofDays(14)).minus(Duration.ofMinutes(30));
        assertThat(performedOnDevice).isBefore(SERVER_NOW.minus(Duration.ofDays(14)));    // raw device time: too old

        SyncResult result = sync(deviceClock, SyncTestWorld.start(order, performedOnDevice));

        assertThat(result.items().get(0).outcome()).isEqualTo(SyncOutcome.APPLIED);
    }

    @Test
    @DisplayName("US-28 - Un reloj que difiere más de 24 horas rechaza todo el lote con validación y no procesa nada")
    void aClockMoreThan24HoursOffRefusesTheBatch() {
        WorkOrder order = world.assignedOrder(ASSIGNED_AT);
        Instant deviceClock = SERVER_NOW.minus(Duration.ofHours(25));

        assertThatThrownBy(() -> sync(deviceClock, SyncTestWorld.start(order, SERVER_NOW.minus(Duration.ofHours(2)))))
                .isInstanceOf(DomainValidationException.class)
                .hasMessage("validation.sync.clock-skew-too-large");

        assertThat(order.getStatus()).isEqualTo(WorkOrderStatus.ASSIGNED);
        assertThat(world.syncRecords.records).isEmpty();
    }

    private static SyncOutcome outcomeOf(SyncResult result, SyncOperation operation) {
        return result.items().stream()
                .filter(item -> item.operationId().equals(operation.operationId()))
                .findFirst().orElseThrow().outcome();
    }
}
