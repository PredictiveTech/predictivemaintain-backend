package pe.edu.upc.predictivemaintain.maintenance.interfaces;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import pe.edu.upc.predictivemaintain.iam.domain.model.valueobjects.RoleName;
import pe.edu.upc.predictivemaintain.maintenance.application.internal.commandservices.AssetCommandServiceImpl;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.aggregates.Asset;
import pe.edu.upc.predictivemaintain.maintenance.interfaces.rest.AssetsController;
import pe.edu.upc.predictivemaintain.maintenance.support.InMemoryAssetRepository;
import pe.edu.upc.predictivemaintain.maintenance.support.InMemoryWorkOrderRepository;
import pe.edu.upc.predictivemaintain.subscription.interfaces.acl.SubscriptionContextFacade;
import pe.edu.upc.predictivemaintain.subscription.support.InMemorySubscriptionRepository;
import pe.edu.upc.predictivemaintain.subscription.support.RecordingCapacityReservationCommandService;
import pe.edu.upc.predictivemaintain.support.MockMvcSupport;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AssetDeactivationControllerTest {

    private static final UUID TENANT = UUID.randomUUID();

    private InMemoryAssetRepository assets;
    private InMemoryWorkOrderRepository workOrders;
    private RecordingCapacityReservationCommandService capacity;
    private Asset pump;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        assets = new InMemoryAssetRepository();
        workOrders = new InMemoryWorkOrderRepository();
        capacity = new RecordingCapacityReservationCommandService();
        SubscriptionContextFacade subscriptions = new SubscriptionContextFacade(null, capacity, null,
                new InMemorySubscriptionRepository(), Clock.fixed(Instant.parse("2026-11-10T12:00:00Z"), ZoneOffset.UTC));
        mvc = MockMvcSupport.standalone(new AssetsController(
                new AssetCommandServiceImpl(assets, workOrders, subscriptions), null, null));
        MockMvcSupport.signIn(TENANT, RoleName.MAINTENANCE_MANAGER);
        pump = assets.addActive(TENANT, "PUMP-01", "Main pump");
    }

    @AfterEach
    void tearDown() {
        MockMvcSupport.signOut();
    }

    @Test
    @DisplayName("US-13 - DELETE /assets/{id} sin órdenes abiertas responde 200 con el activo inactivo")
    void deactivateWithoutOpenOrders() throws Exception {
        mvc.perform(delete("/api/v1/assets/{id}", pump.getId()).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("PUMP-01"))
                .andExpect(jsonPath("$.active").value(false));
    }

    @Test
    @DisplayName("US-13 - DELETE /assets/{id} con órdenes abiertas responde 409 con el número de órdenes y no desactiva")
    void deactivateWithOpenOrdersIsA409() throws Exception {
        workOrders.openOrdersByAsset.put(pump.getId(), 2L);

        mvc.perform(delete("/api/v1/assets/{id}", pump.getId()).accept(MediaType.APPLICATION_JSON)
                        .header("Accept-Language", "en"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET_HAS_OPEN_WORK_ORDERS"))
                .andExpect(jsonPath("$.detail").value(
                        "The asset has 2 open work orders. Repeat the request with force=true to deactivate it anyway"));

        assertThat(pump.isActive()).isTrue();
        assertThat(capacity.releases).isEmpty();
    }

    @Test
    @DisplayName("US-13 - Repetir con ?force=true confirma la desactivación y responde 200")
    void forceTrueConfirms() throws Exception {
        workOrders.openOrdersByAsset.put(pump.getId(), 2L);

        mvc.perform(delete("/api/v1/assets/{id}", pump.getId()).param("force", "true")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        assertThat(pump.isActive()).isFalse();
        assertThat(capacity.releases).hasSize(1);
    }

    @Test
    @DisplayName("US-13 - ?force=false se comporta como sin force: con órdenes abiertas sigue siendo 409")
    void forceFalseStillWarns() throws Exception {
        workOrders.openOrdersByAsset.put(pump.getId(), 1L);

        mvc.perform(delete("/api/v1/assets/{id}", pump.getId()).param("force", "false")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("US-13 - Repetir la desactivación responde 200 otra vez")
    void repeatingReturns200Again() throws Exception {
        mvc.perform(delete("/api/v1/assets/{id}", pump.getId()).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/v1/assets/{id}", pump.getId()).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
    }

    @Test
    @DisplayName("US-13 - Un activo desconocido o de otra empresa responde 404")
    void unknownAssetIsA404() throws Exception {
        mvc.perform(delete("/api/v1/assets/{id}", UUID.randomUUID()).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ASSET_NOT_FOUND"));
    }
}
