package pe.edu.upc.predictivemaintain.maintenance.support;

import pe.edu.upc.predictivemaintain.maintenance.application.commandservices.WorkOrderCommandService;
import pe.edu.upc.predictivemaintain.maintenance.application.internal.commandservices.SyncCommandServiceImpl;
import pe.edu.upc.predictivemaintain.maintenance.application.internal.commandservices.SyncOperationProcessor;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.EvidencePhoto;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.WorkOrder;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.AssignWorkOrderCommand;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.AttachEvidenceCommand;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.CancelWorkOrderCommand;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.CompleteWorkOrderCommand;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.CreateWorkOrderCommand;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.StartWorkOrderCommand;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.SyncOperation;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.SyncOperationType;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Everything the offline-sync tests share: the real SyncCommandServiceImpl and SyncOperationProcessor over
 * in-memory persistence, with a fixed server clock and a technician who owns the work orders.
 *
 * <p>The work-order write service is a thin stand-in that applies START and COMPLETE exactly like
 * WorkOrderCommandServiceImpl does (same aggregate, same state machine, same performedAt handling); the only
 * thing it leaves out is resolving the alert of a completed order, which sync does not depend on.
 */
public class SyncTestWorld {

    public static final UUID TENANT = UUID.randomUUID();
    public static final UUID TECHNICIAN = UUID.randomUUID();
    public static final UUID OTHER_TECHNICIAN = UUID.randomUUID();
    public static final UUID MANAGER = UUID.randomUUID();

    /** The server's clock in every sync test. */
    public static final Instant SERVER_NOW = Instant.parse("2026-10-05T15:00:00Z");

    public final InMemoryWorkOrderRepository workOrders = new InMemoryWorkOrderRepository();
    public final InMemorySyncOperationRepository syncRecords = new InMemorySyncOperationRepository();
    public final SyncOperationProcessor processor;
    public final SyncCommandServiceImpl service;

    public SyncTestWorld() {
        Clock clock = Clock.fixed(SERVER_NOW, ZoneOffset.UTC);
        processor = new SyncOperationProcessor(syncRecords, workOrders, new StateMachineWorkOrderService(clock));
        service = new SyncCommandServiceImpl(processor, clock);
    }

    /** An order assigned to the technician by the manager at the given time (status ASSIGNED). */
    public WorkOrder assignedOrder(Instant assignedAt) {
        WorkOrder order = WorkOrder.open(TENANT, UUID.randomUUID(), MANAGER, assignedAt.minusSeconds(60));
        order.assign(TECHNICIAN, MANAGER, assignedAt);
        return workOrders.store(order);
    }

    /** An order that the technician already started at the given time (status IN_PROGRESS). */
    public WorkOrder startedOrder(Instant startedAt) {
        WorkOrder order = assignedOrder(startedAt.minusSeconds(600));
        order.start(TECHNICIAN, startedAt);
        return workOrders.store(order);
    }

    public static SyncOperation start(WorkOrder order, Instant performedAt) {
        return new SyncOperation(UUID.randomUUID(), order.getId(), SyncOperationType.START, performedAt, null);
    }

    public static SyncOperation complete(WorkOrder order, Instant performedAt, String summary) {
        return new SyncOperation(UUID.randomUUID(), order.getId(), SyncOperationType.COMPLETE, performedAt, summary);
    }

    private class StateMachineWorkOrderService implements WorkOrderCommandService {
        private final Clock clock;

        StateMachineWorkOrderService(Clock clock) {
            this.clock = clock;
        }

        @Override
        public WorkOrder handle(StartWorkOrderCommand command) {
            WorkOrder order = workOrders.findByIdAndTenantId(command.workOrderId(), command.tenantId()).orElseThrow();
            order.assertExpectedVersion(command.expectedVersion());
            order.start(command.actorId(), command.performedAt() != null ? command.performedAt() : clock.instant());
            return workOrders.save(order);
        }

        @Override
        public WorkOrder handle(CompleteWorkOrderCommand command) {
            WorkOrder order = workOrders.findByIdAndTenantId(command.workOrderId(), command.tenantId()).orElseThrow();
            order.assertExpectedVersion(command.expectedVersion());
            order.complete(command.summary(), command.actorId(),
                    command.performedAt() != null ? command.performedAt() : clock.instant());
            return workOrders.save(order);
        }

        @Override
        public WorkOrder handle(CreateWorkOrderCommand command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public WorkOrder handle(AssignWorkOrderCommand command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public WorkOrder handle(CancelWorkOrderCommand command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public EvidencePhoto handle(AttachEvidenceCommand command) {
            throw new UnsupportedOperationException();
        }
    }
}
