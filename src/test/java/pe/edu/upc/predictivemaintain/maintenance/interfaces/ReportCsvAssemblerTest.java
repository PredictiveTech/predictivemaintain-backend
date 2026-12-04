package pe.edu.upc.predictivemaintain.maintenance.interfaces;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.AssetEvent;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.AssetEvent.EventType;
import pe.edu.upc.predictivemaintain.maintenance.application.queryservices.HistoryRow;
import pe.edu.upc.predictivemaintain.maintenance.interfaces.rest.transform.ReportCsvAssembler;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ReportCsvAssemblerTest {

    private static final String HEADER =
            "asset_code,asset_name,event_type,occurred_at,ended_at,severity,status,reference_id";
    private static final UUID REFERENCE = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final Instant T1 = Instant.parse("2026-10-01T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-10-01T12:30:00Z");

    private static HistoryRow alertRow(String code, String name) {
        return new HistoryRow(code, name,
                new AssetEvent(EventType.ALERT, UUID.randomUUID(), REFERENCE, T1, null, "CRITICAL", "IN_REVIEW"));
    }

    private static HistoryRow downtimeRow(String code, String name) {
        return new HistoryRow(code, name,
                new AssetEvent(EventType.DOWNTIME, UUID.randomUUID(), REFERENCE, T1, T2, null, null));
    }

    private static String[] lines(String csv) {
        return csv.split("\r\n", -1);
    }

    // ---------------------------------------------------------------- estructura

    @Test
    @DisplayName("US-16 - La primera línea es la cabecera con las 8 columnas, y cada línea termina en CRLF")
    void headerRowAndLineEndings() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", "Main pump")));

        assertThat(lines(csv)[0]).isEqualTo(HEADER);
        assertThat(lines(csv)[0].split(",")).hasSize(8);
        assertThat(csv).endsWith("\r\n");
        assertThat(csv.replace("\r\n", "")).doesNotContain("\n").doesNotContain("\r");
    }

    @Test
    @DisplayName("US-16 - Sin filas el archivo contiene solo la cabecera")
    void emptyListGivesOnlyTheHeader() {
        assertThat(ReportCsvAssembler.toCsv(List.of())).isEqualTo(HEADER + "\r\n");
    }

    @Test
    @DisplayName("US-16 - Una alerta deja vacía la columna ended_at y rellena severidad y estado")
    void alertRowLayout() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", "Main pump")));

        assertThat(lines(csv)[1]).isEqualTo(
                "PUMP-01,Main pump,ALERT,2026-10-01T10:00:00Z,,CRITICAL,IN_REVIEW,"
                        + "11111111-2222-3333-4444-555555555555");
    }

    @Test
    @DisplayName("US-16 - Una parada rellena ended_at y deja vacías severidad y estado")
    void downtimeRowLayout() {
        String csv = ReportCsvAssembler.toCsv(List.of(downtimeRow("PUMP-01", "Main pump")));

        assertThat(lines(csv)[1]).isEqualTo(
                "PUMP-01,Main pump,DOWNTIME,2026-10-01T10:00:00Z,2026-10-01T12:30:00Z,,,"
                        + "11111111-2222-3333-4444-555555555555");
    }

    @Test
    @DisplayName("US-16 - Hay una línea por evento, en el orden recibido, y todas con 8 columnas")
    void oneLinePerEvent() {
        String csv = ReportCsvAssembler.toCsv(List.of(
                alertRow("A-1", "First"), downtimeRow("B-2", "Second"), alertRow("C-3", "Third")));

        String[] lines = lines(csv);
        assertThat(lines).hasSize(5);                       // header + 3 rows + the empty piece after the last CRLF
        assertThat(lines[1]).startsWith("A-1,");
        assertThat(lines[2]).startsWith("B-2,");
        assertThat(lines[3]).startsWith("C-3,");
    }

    // ---------------------------------------------------------------- escape

    @Test
    @DisplayName("US-16 - Un valor con coma va entre comillas para no partirse en dos columnas")
    void valueWithCommaIsQuoted() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", "Pump, main line")));

        assertThat(lines(csv)[1]).startsWith("PUMP-01,\"Pump, main line\",ALERT,");
    }

    @Test
    @DisplayName("US-16 - Una comilla dentro del valor se duplica y el valor va entre comillas")
    void valueWithQuotesIsEscaped() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", "The \"big\" pump")));

        assertThat(lines(csv)[1]).startsWith("PUMP-01,\"The \"\"big\"\" pump\",ALERT,");
    }

    @Test
    @DisplayName("US-16 - Coma y comillas juntas: el valor queda entre comillas y las comillas internas duplicadas")
    void valueWithCommaAndQuotes() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", "Pump \"A\", north")));

        assertThat(lines(csv)[1]).startsWith("PUMP-01,\"Pump \"\"A\"\", north\",ALERT,");
    }

    @Test
    @DisplayName("US-16 - Un salto de línea dentro del valor no rompe la fila: el valor va entre comillas")
    void valueWithLineBreakIsQuoted() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", "Line one\nLine two")));

        assertThat(csv).contains("\"Line one\nLine two\"");
        // Only the CRLF record separators remain outside quotes: header + 1 row.
        assertThat(csv.replace("\"Line one\nLine two\"", "X").split("\r\n")).hasSize(2);
    }

    @Test
    @DisplayName("US-16 - Un valor normal no se entrecomilla")
    void plainValueIsNotQuoted() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", "Main pump")));

        assertThat(lines(csv)[1]).doesNotContain("\"");
    }

    @Test
    @DisplayName("US-16 - Un valor que empieza con = + - o @ se neutraliza con una comilla simple (inyección de fórmulas)")
    void formulaInjectionIsNeutralized() {
        for (String dangerous : List.of("=SUM(A1)", "+1+1", "-2+3", "@SUM(A1)")) {
            String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", dangerous)));

            assertThat(lines(csv)[1]).as(dangerous).startsWith("PUMP-01,'" + dangerous + ",ALERT,");
        }
    }

    @Test
    @DisplayName("US-16 - Una fórmula con comillas se neutraliza Y se entrecomilla: la comilla simple queda dentro del campo")
    void formulaWithQuotesIsNeutralizedAndQuoted() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", "=HYPERLINK(\"http://evil\")")));

        assertThat(lines(csv)[1]).startsWith("PUMP-01,\"'=HYPERLINK(\"\"http://evil\"\")\",ALERT,");
    }

    @Test
    @DisplayName("US-16 - Una fórmula con coma recibe la comilla simple y además las comillas de CSV")
    void formulaWithCommaIsNeutralizedAndQuoted() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("PUMP-01", "=1,2")));

        assertThat(lines(csv)[1]).startsWith("PUMP-01,\"'=1,2\",ALERT,");
    }

    @Test
    @DisplayName("US-16 - Los caracteres no ASCII (tildes, ñ) pasan intactos")
    void accentsArePreserved() {
        String csv = ReportCsvAssembler.toCsv(List.of(alertRow("BOM-01", "Bomba de refrigeración, línea ñ")));

        assertThat(lines(csv)[1]).contains("\"Bomba de refrigeración, línea ñ\"");
    }
}
