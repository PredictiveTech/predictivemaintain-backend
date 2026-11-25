package pe.edu.upc.predictivemaintain.maintenance.support;

import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.WorkOrder;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.WorkOrderChange;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.WorkOrderStatus;
import pe.edu.upc.predictivemaintain.maintenance.domain.repositories.WorkOrderRepository;
import pe.edu.upc.predictivemaintain.shared.domain.model.valueobjects.PageQuery;
import pe.edu.upc.predictivemaintain.shared.domain.model.valueobjects.PagedResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * In-memory WorkOrderRepository. Like the real one, save() stores the history entries the order accumulated.
 * "Open orders per asset" is configured by the test, because the real query joins work orders with alerts.
 */
public class InMemoryWorkOrderRepository implements WorkOrderRepository {

    public final Map<UUID, WorkOrder> orders = new LinkedHashMap<>();
    public final Map<UUID, List<WorkOrderChange>> history = new HashMap<>();
    public final Map<UUID, Long> openOrdersByAsset = new HashMap<>();

    /** Stores an order as if it had been created earlier, with its first history entry. */
    public WorkOrder store(WorkOrder order) {
        return save(order);
    }

    /** Appends a history entry made by someone else (for example a manager reassigning on the server). */
    public void addServerChange(WorkOrder order, UUID actorId, WorkOrderStatus from, WorkOrderStatus to,
                                Instant at) {
        history.computeIfAbsent(order.getId(), id -> new ArrayList<>()).add(WorkOrderChange.create(
                order.getTenantId(), order.getId(), actorId, from, to, null, order.getAssignedUserId(), at));
    }

    @Override
    public WorkOrder save(WorkOrder order) {
        orders.put(order.getId(), order);
        history.computeIfAbsent(order.getId(), id -> new ArrayList<>()).addAll(order.drainChanges());
        return order;
    }

    @Override
    public Optional<WorkOrder> findByIdAndTenantId(UUID id, UUID tenantId) {
        return Optional.ofNullable(orders.get(id)).filter(order -> order.getTenantId().equals(tenantId));
    }

    @Override
    public Optional<WorkOrder> findByAlertIdAndTenantId(UUID alertId, UUID tenantId) {
        return orders.values().stream()
                .filter(order -> order.getAlertId().equals(alertId) && order.getTenantId().equals(tenantId))
                .findFirst();
    }

    @Override
    public PagedResult<WorkOrder> search(UUID tenantId, UUID assignedUserId, WorkOrderStatus status,
                                         PageQuery page) {
        throw new UnsupportedOperationException("not needed by these tests");
    }

    @Override
    public long countOpenByAssetId(UUID tenantId, UUID assetId) {
        return openOrdersByAsset.getOrDefault(assetId, 0L);
    }

    @Override
    public List<WorkOrderChange> findHistory(UUID tenantId, UUID workOrderId) {
        return List.copyOf(history.getOrDefault(workOrderId, List.of()));
    }
}
