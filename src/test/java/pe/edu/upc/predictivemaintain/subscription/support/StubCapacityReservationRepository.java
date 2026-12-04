package pe.edu.upc.predictivemaintain.subscription.support;

import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.CapacityReservation;
import pe.edu.upc.predictivemaintain.subscription.domain.repositories.CapacityReservationRepository;

import java.util.Optional;
import java.util.UUID;

/** Only answers "how many assets are in use": that is the one thing the plan and panel use cases ask. */
public class StubCapacityReservationRepository implements CapacityReservationRepository {

    /** Reservations currently holding a slot (RESERVED or CONFIRMED). */
    public long occupied;

    @Override
    public long countOccupiedBySubscriptionId(UUID subscriptionId) {
        return occupied;
    }

    @Override
    public CapacityReservation save(CapacityReservation reservation) {
        throw new UnsupportedOperationException("not needed by these tests");
    }

    @Override
    public Optional<CapacityReservation> findByIdAndTenantId(UUID id, UUID tenantId) {
        throw new UnsupportedOperationException("not needed by these tests");
    }

    @Override
    public Optional<CapacityReservation> findByTenantIdAndOperationId(UUID tenantId, UUID operationId) {
        throw new UnsupportedOperationException("not needed by these tests");
    }
}
