package pe.edu.upc.predictivemaintain.maintenance.support;

import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.SyncOperationRecord;
import pe.edu.upc.predictivemaintain.maintenance.domain.repositories.SyncOperationRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class InMemorySyncOperationRepository implements SyncOperationRepository {

    public final List<SyncOperationRecord> records = new ArrayList<>();

    @Override
    public SyncOperationRecord save(SyncOperationRecord record) {
        records.add(record);
        return record;
    }

    @Override
    public Optional<SyncOperationRecord> findByTenantIdAndOperationId(UUID tenantId, UUID operationId) {
        return records.stream()
                .filter(record -> record.tenantId().equals(tenantId) && record.operationId().equals(operationId))
                .findFirst();
    }
}
