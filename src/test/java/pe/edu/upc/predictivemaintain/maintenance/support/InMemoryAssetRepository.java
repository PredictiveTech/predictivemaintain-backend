package pe.edu.upc.predictivemaintain.maintenance.support;

import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.Asset;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.Criticality;
import pe.edu.upc.predictivemaintain.maintenance.domain.repositories.AssetRepository;
import pe.edu.upc.predictivemaintain.shared.domain.model.valueobjects.PageQuery;
import pe.edu.upc.predictivemaintain.shared.domain.model.valueobjects.PagedResult;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** In-memory AssetRepository shared by the maintenance, reporting and telemetry tests. */
public class InMemoryAssetRepository implements AssetRepository {

    public final Map<UUID, Asset> assets = new LinkedHashMap<>();

    /** Creates and stores an ACTIVE asset of the tenant. */
    public Asset addActive(UUID tenantId, String code, String name) {
        Asset asset = Asset.register(UUID.randomUUID(), tenantId, code, name, "Plant 1", null, "Line A",
                "PUMP", Criticality.HIGH, null, UUID.randomUUID());
        assets.put(asset.getId(), asset);
        return asset;
    }

    @Override
    public Asset save(Asset asset) {
        assets.put(asset.getId(), asset);
        return asset;
    }

    @Override
    public Optional<Asset> findByIdAndTenantId(UUID id, UUID tenantId) {
        return Optional.ofNullable(assets.get(id)).filter(asset -> asset.getTenantId().equals(tenantId));
    }

    @Override
    public boolean existsByTenantIdAndCode(UUID tenantId, String code) {
        return assets.values().stream()
                .anyMatch(asset -> asset.getTenantId().equals(tenantId) && asset.getCode().equals(code));
    }

    @Override
    public List<Asset> findAllByIdsAndTenantId(Collection<UUID> ids, UUID tenantId) {
        return assets.values().stream()
                .filter(asset -> ids.contains(asset.getId()) && asset.getTenantId().equals(tenantId))
                .toList();
    }

    @Override
    public PagedResult<Asset> search(UUID tenantId, String productionLine, String assetType,
                                     boolean includeInactive, PageQuery page) {
        throw new UnsupportedOperationException("not needed by these tests");
    }
}
