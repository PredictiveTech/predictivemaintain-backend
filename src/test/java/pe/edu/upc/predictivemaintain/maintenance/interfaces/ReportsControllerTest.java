package pe.edu.upc.predictivemaintain.maintenance.interfaces;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import pe.edu.upc.predictivemaintain.iam.domain.model.valueobjects.RoleName;
import pe.edu.upc.predictivemaintain.maintenance.application.errors.ReportError;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.AssetEvent;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.AssetEvent.EventType;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.AvailabilityReport;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.ComparisonRow;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.HistoryRow;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.OeeReport;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.ReportQueryService;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.queries.GetAvailabilityReportQuery;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.queries.GetComparisonReportQuery;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.queries.GetHistoryExportQuery;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.queries.GetOeeReportQuery;
import pe.edu.upc.predictivemaintain.maintenance.domain.model.valueobjects.ReportPeriod;
import pe.edu.upc.predictivemaintain.maintenance.interfaces.rest.ReportsController;
import pe.edu.upc.predictivemaintain.shared.application.errors.ApplicationException;
import pe.edu.upc.predictivemaintain.support.MockMvcSupport;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReportsControllerTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PUMP = UUID.randomUUID();
    private static final UUID IDLE = UUID.randomUUID();
    private static final String FROM = "2026-10-01T00:00:00Z";
    private static final String TO = "2026-10-02T00:00:00Z";
    private static final ReportPeriod PERIOD = new ReportPeriod(Instant.parse(FROM), Instant.parse(TO));

    private FakeReportQueryService reports;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        reports = new FakeReportQueryService();
        mvc = MockMvcSupport.standalone(new ReportsController(reports));
        MockMvcSupport.signIn(TENANT, RoleName.MAINTENANCE_MANAGER);
    }

    @AfterEach
    void tearDown() {
        MockMvcSupport.signOut();
    }

    // ---------------------------------------------------------------- US-15 /reports/comparison

    @Test
    @DisplayName("US-15 - /reports/comparison devuelve una fila por activo y pasa la empresa del token, no la de la petición")
    void comparisonReturnsOneRowPerAsset() throws Exception {
        reports.comparison = List.of(
                new ComparisonRow(PUMP, "PUMP-01", "Main pump", 3, 1, 2, 21_600, 75.0),
                new ComparisonRow(IDLE, "CMP-03", "Compressor", 0, 0, 0, 0, 100.0));

        mvc.perform(get("/api/v1/reports/comparison")
                        .param("assetIds", PUMP + "," + IDLE).param("from", FROM).param("to", TO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].assetCode").value("PUMP-01"))
                .andExpect(jsonPath("$[0].alerts").value(3))
                .andExpect(jsonPath("$[0].criticalAlerts").value(1))
                .andExpect(jsonPath("$[0].stops").value(2))
                .andExpect(jsonPath("$[0].downtimeSeconds").value(21_600))
                .andExpect(jsonPath("$[0].availabilityPercent").value(75.0));

        assertThat(reports.comparisonQuery.tenantId()).isEqualTo(TENANT);
        assertThat(reports.comparisonQuery.assetIds()).containsExactly(PUMP, IDLE);
        assertThat(reports.comparisonQuery.from()).isEqualTo(Instant.parse(FROM));
        assertThat(reports.comparisonQuery.to()).isEqualTo(Instant.parse(TO));
    }

    @Test
    @DisplayName("US-15 - Un activo sin datos en la ventana llega con ceros y 100%")
    void comparisonShowsAnAssetWithoutData() throws Exception {
        reports.comparison = List.of(new ComparisonRow(IDLE, "CMP-03", "Compressor", 0, 0, 0, 0, 100.0));

        mvc.perform(get("/api/v1/reports/comparison")
                        .param("assetIds", IDLE.toString()).param("from", FROM).param("to", TO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].alerts").value(0))
                .andExpect(jsonPath("$[0].stops").value(0))
                .andExpect(jsonPath("$[0].downtimeSeconds").value(0))
                .andExpect(jsonPath("$[0].availabilityPercent").value(100.0));
    }

    @Test
    @DisplayName("US-15 - Sin assetIds la petición se rechaza con 400")
    void comparisonRequiresAssetIds() throws Exception {
        mvc.perform(get("/api/v1/reports/comparison").param("from", FROM).param("to", TO))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("US-15 - Un assetId que no es un UUID se rechaza con 400 y el nombre del parámetro")
    void comparisonRejectsMalformedIds() throws Exception {
        mvc.perform(get("/api/v1/reports/comparison")
                        .param("assetIds", "not-a-uuid").param("from", FROM).param("to", TO)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.assetIds").exists());
    }

    // ---------------------------------------------------------------- US-16 /reports/history/export

    @Test
    @DisplayName("US-16 - /reports/history/export responde text/csv UTF-8 como descarga adjunta")
    void exportIsACsvAttachment() throws Exception {
        reports.history = List.of(alertRow("PUMP-01", "Main pump"));

        mvc.perform(get("/api/v1/reports/history/export")
                        .param("assetIds", PUMP.toString()).param("from", FROM).param("to", TO)
                        .accept("text/csv"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"maintenance-history.csv\""));
    }

    @Test
    @DisplayName("US-16 - El cuerpo es el CSV: cabecera primero y una línea por evento")
    void exportBodyHasHeaderAndRows() throws Exception {
        reports.history = List.of(alertRow("PUMP-01", "Main pump"), alertRow("FAN-02", "Cooling fan"));

        String body = mvc.perform(get("/api/v1/reports/history/export")
                        .param("assetIds", PUMP.toString()).param("from", FROM).param("to", TO)
                        .accept("text/csv"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        String[] lines = body.split("\r\n");
        assertThat(lines).hasSize(3);
        assertThat(lines[0]).isEqualTo(
                "asset_code,asset_name,event_type,occurred_at,ended_at,severity,status,reference_id");
        assertThat(lines[1]).startsWith("PUMP-01,Main pump,ALERT,");
        assertThat(lines[2]).startsWith("FAN-02,Cooling fan,ALERT,");
        assertThat(reports.historyQuery.tenantId()).isEqualTo(TENANT);
    }

    @Test
    @DisplayName("US-16 - Los valores con comas y comillas llegan escapados en la respuesta HTTP")
    void exportEscapesCommasAndQuotes() throws Exception {
        reports.history = List.of(alertRow("PUMP-01", "Pump \"A\", north"));

        String body = mvc.perform(get("/api/v1/reports/history/export")
                        .param("assetIds", PUMP.toString()).param("from", FROM).param("to", TO)
                        .accept("text/csv"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(body.split("\r\n")[1]).startsWith("PUMP-01,\"Pump \"\"A\"\", north\",ALERT,");
    }

    @Test
    @DisplayName("US-16 - Si no hay nada que exportar la respuesta es 404 REPORT_EMPTY, no un CSV vacío")
    void exportWithNothingIsA404() throws Exception {
        reports.historyFailure = new ApplicationException(ReportError.REPORT_EMPTY);

        mvc.perform(get("/api/v1/reports/history/export")
                        .param("assetIds", PUMP.toString()).param("from", FROM).param("to", TO)
                        .accept("text/csv", "application/json"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPORT_EMPTY"));
    }

    // ---------------------------------------------------------------- US-31 /reports/oee

    @Test
    @DisplayName("US-31 - /reports/oee devuelve los tres factores y el OEE")
    void oeeReturnsTheThreeFactors() throws Exception {
        reports.oee = new OeeReport(PUMP, "PUMP-01", PERIOD, 1, 87.5, 79.37, 95.0, 65.97, List.of());

        mvc.perform(get("/api/v1/reports/oee")
                        .param("assetId", PUMP.toString()).param("from", FROM).param("to", TO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assetCode").value("PUMP-01"))
                .andExpect(jsonPath("$.windows").value(1))
                .andExpect(jsonPath("$.availabilityPercent").value(87.5))
                .andExpect(jsonPath("$.performancePercent").value(79.37))
                .andExpect(jsonPath("$.qualityPercent").value(95.0))
                .andExpect(jsonPath("$.oeePercent").value(65.97))
                .andExpect(jsonPath("$.unavailableComponents.length()").value(0));
    }

    @Test
    @DisplayName("TS-12 - Con un factor sin datos, ese factor y el OEE llegan como null y el factor se nombra en unavailableComponents")
    void oeeWithAMissingFactorKeepsNullsAndNamesIt() throws Exception {
        reports.oee = new OeeReport(PUMP, "PUMP-01", PERIOD, 1, 87.5, null, null, null,
                List.of("PERFORMANCE", "QUALITY"));

        String json = mvc.perform(get("/api/v1/reports/oee")
                        .param("assetId", PUMP.toString()).param("from", FROM).param("to", TO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availabilityPercent").value(87.5))
                .andExpect(jsonPath("$.performancePercent").doesNotExist())
                .andExpect(jsonPath("$.qualityPercent").doesNotExist())
                .andExpect(jsonPath("$.oeePercent").doesNotExist())
                .andExpect(jsonPath("$.unavailableComponents[0]").value("PERFORMANCE"))
                .andExpect(jsonPath("$.unavailableComponents[1]").value("QUALITY"))
                .andReturn().getResponse().getContentAsString();

        // null is serialized as null, never as 0: a missing factor must not look like a measured zero.
        assertThat(json).contains("\"oeePercent\":null").contains("\"performancePercent\":null");
    }

    @Test
    @DisplayName("TS-12 - Un activo sin ventanas devuelve OEE null y los tres factores como no disponibles")
    void oeeWithoutWindows() throws Exception {
        reports.oee = new OeeReport(PUMP, "PUMP-01", PERIOD, 0, null, null, null, null,
                List.of("AVAILABILITY", "PERFORMANCE", "QUALITY"));

        mvc.perform(get("/api/v1/reports/oee")
                        .param("assetId", PUMP.toString()).param("from", FROM).param("to", TO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.windows").value(0))
                .andExpect(jsonPath("$.oeePercent").doesNotExist())
                .andExpect(jsonPath("$.unavailableComponents.length()").value(3));
    }

    // ---------------------------------------------------------------- /reports/availability (TS-07 por HTTP)

    @Test
    @DisplayName("TS-07 - /reports/availability informa porcentaje, segundos de parada y si hubo eventos")
    void availabilityEndpoint() throws Exception {
        reports.availability = new AvailabilityReport(PUMP, "PUMP-01", PERIOD, 75.0, 21_600, 86_400,
                List.of(new AssetEvent(EventType.DOWNTIME, PUMP, UUID.randomUUID(),
                        Instant.parse("2026-10-01T08:00:00Z"), Instant.parse("2026-10-01T14:00:00Z"), null, null)));

        mvc.perform(get("/api/v1/reports/availability")
                        .param("assetId", PUMP.toString()).param("from", FROM).param("to", TO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availabilityPercent").value(75.0))
                .andExpect(jsonPath("$.downtimeSeconds").value(21_600))
                .andExpect(jsonPath("$.periodSeconds").value(86_400))
                .andExpect(jsonPath("$.events.length()").value(1))
                .andExpect(jsonPath("$.events[0].type").value("DOWNTIME"));
    }

    // ---------------------------------------------------------------- helpers

    private static HistoryRow alertRow(String code, String name) {
        return new HistoryRow(code, name, new AssetEvent(EventType.ALERT, PUMP, UUID.randomUUID(),
                Instant.parse("2026-10-01T10:00:00Z"), null, "CRITICAL", "IN_REVIEW"));
    }

    /** Answers with what each test sets up and remembers the query it received. */
    private static class FakeReportQueryService implements ReportQueryService {
        AvailabilityReport availability;
        List<ComparisonRow> comparison = new ArrayList<>();
        List<HistoryRow> history = new ArrayList<>();
        ApplicationException historyFailure;
        OeeReport oee;

        GetComparisonReportQuery comparisonQuery;
        GetHistoryExportQuery historyQuery;

        @Override
        public AvailabilityReport handle(GetAvailabilityReportQuery query) {
            return availability;
        }

        @Override
        public List<ComparisonRow> handle(GetComparisonReportQuery query) {
            comparisonQuery = query;
            return comparison;
        }

        @Override
        public List<HistoryRow> handle(GetHistoryExportQuery query) {
            historyQuery = query;
            if (historyFailure != null) {
                throw historyFailure;
            }
            return history;
        }

        @Override
        public OeeReport handle(GetOeeReportQuery query) {
            return oee;
        }
    }
}
