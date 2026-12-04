package pe.edu.upc.predictivemaintain.subscription.support;

import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.SubscriptionPlan;
import pe.edu.upc.predictivemaintain.subscription.domain.repositories.SubscriptionPlanRepository;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class InMemorySubscriptionPlanRepository implements SubscriptionPlanRepository {

    public final Map<UUID, SubscriptionPlan> plans = new LinkedHashMap<>();

    @Override
    public SubscriptionPlan save(SubscriptionPlan plan) {
        plans.put(plan.getId(), plan);
        return plan;
    }

    @Override
    public Optional<SubscriptionPlan> findByName(String name) {
        return plans.values().stream().filter(plan -> plan.getName().equals(name)).findFirst();
    }

    @Override
    public boolean existsByName(String name) {
        return findByName(name).isPresent();
    }

    @Override
    public List<SubscriptionPlan> findAllOrderedByAssetLimit() {
        return plans.values().stream().sorted(Comparator.comparingInt(SubscriptionPlan::getAssetLimit)).toList();
    }

    @Override
    public Optional<SubscriptionPlan> findById(UUID id) {
        return Optional.ofNullable(plans.get(id));
    }
}
