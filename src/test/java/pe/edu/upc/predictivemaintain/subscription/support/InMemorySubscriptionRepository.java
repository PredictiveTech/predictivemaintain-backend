package pe.edu.upc.predictivemaintain.subscription.support;

import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.Subscription;
import pe.edu.upc.predictivemaintain.subscription.domain.model.valueobjects.SubscriptionStatus;
import pe.edu.upc.predictivemaintain.subscription.domain.repositories.SubscriptionRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** In-memory SubscriptionRepository. It records the window of the last findActiveEndingBetween call. */
public class InMemorySubscriptionRepository implements SubscriptionRepository {

    public final List<Subscription> subscriptions = new ArrayList<>();
    public Instant lastEndingFrom;
    public Instant lastEndingTo;

    @Override
    public Subscription save(Subscription subscription) {
        subscriptions.removeIf(existing -> existing.getId().equals(subscription.getId()));
        subscriptions.add(subscription);
        return subscription;
    }

    @Override
    public Optional<Subscription> findCurrentByTenantId(UUID tenantId) {
        return subscriptions.stream()
                .filter(subscription -> subscription.getTenantId().equals(tenantId))
                .max(Comparator.comparing(Subscription::getStartsAt));
    }

    @Override
    public Optional<Subscription> findCurrentForUpdate(UUID tenantId) {
        return findCurrentByTenantId(tenantId);
    }

    /** Same contract as the real query: ACTIVE and ending after "from" and not after "to". */
    @Override
    public List<Subscription> findActiveEndingBetween(Instant from, Instant to) {
        lastEndingFrom = from;
        lastEndingTo = to;
        return subscriptions.stream()
                .filter(subscription -> subscription.getStatus() == SubscriptionStatus.ACTIVE)
                .filter(subscription -> subscription.getEndsAt().isAfter(from)
                        && !subscription.getEndsAt().isAfter(to))
                .toList();
    }
}
