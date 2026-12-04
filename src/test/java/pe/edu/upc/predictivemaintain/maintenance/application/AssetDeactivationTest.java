package pe.edu.upc.predictivemaintain.maintenance.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.maintenance.application.errors.MaintenanceError;
import pe.edu.upc.predictivemaintain.maintenance.application.internal.commandservices.AssetCommandServiceImpl;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.Asset;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.DeactivateAssetCommand;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.commands.UpdateAssetCommand;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.Criticality;
import pe.edu.upc.predictivemaintain.maintenance.support.InMemoryAssetRepository;
import pe.edu.upc.predictivemaintain.maintenance.support.InMemoryWorkOrderRepository;
import pe.edu.upc.predictivemaintain.shared.application.errors.ApplicationException;
import pe.edu.upc.predictivemaintain.subscription.interfaces.acl.SubscriptionContextFacade;
import pe.edu.upc.predictivemaintain.subscription.support.InMemorySubscriptionRepository;
import pe.edu.upc.predictivemaintain.subscription.support.RecordingCapacityReservationCommandService;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssetDeactivationTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID OTHER_TENANT = UUID.randomUUID();

    private InMemoryAssetRepository assets;
    private InMemoryWorkOrderRepository workOrders;
    private RecordingCapacityReservationCommandService capacity;
    private AssetCommandServiceImpl service;
    private Asset pump;

    @BeforeEach
    void setUp() {
        assets = new InMemoryAssetRepository();
        workOrders = new InMemoryWorkOrderRepository();
        capacity = new RecordingCapacityReservationCommandService();
        SubscriptionContextFacade subscriptionFacade = new SubscriptionContextFacade(null, capacity, null,
                new InMemorySubscriptionRepository(), Clock.fixed(Instant.parse("2026-11-10T12:00:00Z"), ZoneOffset.UTC));
        service = new AssetCommandServiceImpl(assets, workOrders, subscriptionFacade);
        pump = assets.addActive(TENANT, "PUMP-01", "Main pump");
    }

    // ---------------------------------------------------------------- US-13 escenario 1: sin órdenes abiertas

    @Test
    @DisplayName("US-13 - Sin órdenes abiertas el activo se desactiva y libera su cupo del plan")
    void deactivatesAndReleasesItsSlot() {
        Asset result = service.handle(new DeactivateAssetCommand(TENANT, pump.getId()));

        assertThat(result.isActive()).isFalse();
        assertThat(assets.findByIdAndTenantId(pump.getId(), TENANT).orElseThrow().isActive()).isFalse();
        assertThat(capacity.releases).singleElement().satisfies(release -> {
            assertThat(release.tenantId()).isEqualTo(TENANT);
            assertThat(release.reservationId()).isEqualTo(pump.getCapacityReservationId());
        });
    }

    // ---------------------------------------------------------------- US-13 escenario 2: órdenes abiertas

    @Test
    @DisplayName("US-13 - Con órdenes de trabajo abiertas la desactivación se rechaza con 409 y el activo sigue activo")
    void openWorkOrdersBlockTheDeactivation() {
        workOrders.openOrdersByAsset.put(pump.getId(), 2L);

        assertThatThrownBy(() -> service.handle(new DeactivateAssetCommand(TENANT, pump.getId())))
                .isInstanceOfSatisfying(ApplicationException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(MaintenanceError.ASSET_HAS_OPEN_WORK_ORDERS);
                    assertThat(ex.getErrorCode().status()).isEqualTo(409);
                    assertThat(ex.getArguments()).containsExactly(2L);          // the warning says how many
                });

        assertThat(pump.isActive()).isTrue();
        assertThat(capacity.releases).isEmpty();                               // the slot is NOT released
    }

    @Test
    @DisplayName("US-13 - Con force=true se confirma la desactivación aunque haya órdenes abiertas")
    void forceConfirmsTheDeactivation() {
        workOrders.openOrdersByAsset.put(pump.getId(), 2L);

        Asset result = service.handle(new DeactivateAssetCommand(TENANT, pump.getId(), true));

        assertThat(result.isActive()).isFalse();
        assertThat(capacity.releases).hasSize(1);
    }

    @Test
    @DisplayName("US-13 - force=true sin órdenes abiertas también desactiva (no hace falta que haya algo que forzar)")
    void forceWithoutOpenOrdersStillWorks() {
        Asset result = service.handle(new DeactivateAssetCommand(TENANT, pump.getId(), true));

        assertThat(result.isActive()).isFalse();
    }

    @Test
    @DisplayName("US-13 - Una sola orden abierta ya basta para el aviso")
    void aSingleOpenOrderIsEnough() {
        workOrders.openOrdersByAsset.put(pump.getId(), 1L);

        assertThatThrownBy(() -> service.handle(new DeactivateAssetCommand(TENANT, pump.getId())))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MaintenanceError.ASSET_HAS_OPEN_WORK_ORDERS));
    }

    // ---------------------------------------------------------------- idempotencia y aislamiento

    @Test
    @DisplayName("US-13 - Repetir la desactivación responde éxito y no libera el cupo por segunda vez")
    void repeatingTheDeactivationIsIdempotent() {
        service.handle(new DeactivateAssetCommand(TENANT, pump.getId()));
        workOrders.openOrdersByAsset.put(pump.getId(), 3L);      // even if orders appear later: nothing to do

        Asset again = service.handle(new DeactivateAssetCommand(TENANT, pump.getId()));

        assertThat(again.isActive()).isFalse();
        assertThat(capacity.releases).hasSize(1);
    }

    @Test
    @DisplayName("US-13 - Un activo de otra empresa responde ASSET_NOT_FOUND y no se toca")
    void anotherTenantsAssetIsNotFound() {
        Asset foreign = assets.addActive(OTHER_TENANT, "X-1", "Foreign");

        assertThatThrownBy(() -> service.handle(new DeactivateAssetCommand(TENANT, foreign.getId(), true)))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MaintenanceError.ASSET_NOT_FOUND));
        assertThat(foreign.isActive()).isTrue();
        assertThat(capacity.releases).isEmpty();
    }

    @Test
    @DisplayName("US-13 - Un activo desactivado ya no se puede editar (ASSET_INACTIVE, 409)")
    void aDeactivatedAssetCannotBeEdited() {
        service.handle(new DeactivateAssetCommand(TENANT, pump.getId()));

        assertThatThrownBy(() -> service.handle(new UpdateAssetCommand(TENANT, pump.getId(), "New name", "Plant 2",
                null, "Line B", "PUMP", Criticality.LOW, null, null)))
                .isInstanceOfSatisfying(ApplicationException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(MaintenanceError.ASSET_INACTIVE));
    }
}
