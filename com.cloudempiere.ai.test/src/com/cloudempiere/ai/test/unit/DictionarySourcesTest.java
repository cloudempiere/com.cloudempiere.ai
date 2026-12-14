package com.cloudempiere.ai.test.unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.rag.RagAccess;
import com.cloudempiere.ai.rag.RagService;
import com.cloudempiere.ai.rag.ingest.ADMetadataIngestor;
import com.cloudempiere.ai.rag.ingest.ADMetadataIngestor.TextColumn;
import com.cloudempiere.ai.rag.ingest.DictionarySources;
import com.cloudempiere.ai.rag.ingest.DictionarySources.Source;
import com.cloudempiere.ai.test.categories.UnitTest;

/**
 * The list of dictionary sources and the generic text of the dictionary ingestion (ADR-072, CLD-3132).
 */
@UnitTest
public class DictionarySourcesTest {

    static final Path SCHEMA = Paths.get("com.cloudempiere.ai.core", "schema", "rag-sources.v1.schema.json");
    static final String SCRIPT = "202612142100_CLD-3132.sql";

    static Path repoFile(Path rel) {
        return Files.exists(rel) ? rel : Paths.get("..").resolve(rel);
    }

    private static JSONObject schema() throws Exception {
        return new JSONObject(Files.readString(repoFile(SCHEMA), StandardCharsets.UTF_8));
    }

    @Test
    void schemaDefaultIsTheBuiltInList() throws Exception {
        JSONObject sources = schema().getJSONObject("properties").getJSONObject("sources");
        String values = new JSONObject().put("sources", sources.getJSONArray("default")).toString();
        assertThat(DictionarySources.parse(values)).isEqualTo(DictionarySources.BUILT_IN);
    }

    @Test
    void everyTableOfTheSchemaHasAnAccessRule() throws Exception {
        JSONObject table = schema().getJSONObject("properties").getJSONObject("sources").getJSONObject("items")
            .getJSONObject("properties").getJSONObject("table");
        for (Object name : table.getJSONArray("enum")) {
            assertThat(RagAccess.Rule.forTable((String) name)).as(name.toString()).isNotNull();
        }
        assertThat(table.getJSONArray("enum").length()).isEqualTo(RagAccess.Rule.values().length);
    }

    @Test
    void migrationHoldsTheSchemaFile() throws Exception {
        JSONObject schema = schema();
        String sql = Files.readString(repoFile(Paths.get("migration", "postgresql", SCRIPT)), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("'(\\{\"\\$schema\":\"[^\"]*\",\"\\$id\":\"" + Pattern.quote(schema.getString("$id"))
            + "\".*?\\})' AS JSONB\\)", Pattern.DOTALL).matcher(sql);
        assertThat(m.find()).as("literal of the schema").isTrue();
        assertThat(new JSONObject(m.group(1).replace("''", "'")).similar(schema)).as("equals the file").isTrue();
        assertThat(sql.lines().skip(1).findFirst().orElse(""))
            .isEqualTo("SELECT register_migration_script('" + SCRIPT + "') FROM dual");
    }

    @Test
    void wrongEntriesAreSkippedTheOthersCount() {
        String json = "{\"sources\":["
            + "{\"kind\":\"window\",\"table\":\"AD_Window\"},"
            + "{\"kind\":\"field\",\"table\":\"AD_Field\"},"            // no access rule
            + "{\"kind\":\"Bad Kind\",\"table\":\"AD_Form\"},"          // kind not lower-case letters
            + "{\"kind\":\"window\",\"table\":\"AD_Form\"},"            // listed twice
            + "{\"kind\":\"form\",\"table\":\"AD_Form\",\"enabled\":false},"
            + "{\"kind\":\"report\",\"table\":\"ad_process\",\"where\":{\"IsReport\":1}}," // where value not text
            + "{\"kind\":\"report\",\"table\":\"ad_process\",\"where\":{\"IsReport\":\"Y\"}},"
            + "\"text\"]}";
        List<Source> sources = DictionarySources.parse(json);
        assertThat(sources).extracting(Source::kind).containsExactly("window", "report");
        assertThat(sources.get(1).rule()).isEqualTo(RagAccess.Rule.PROCESS);
        assertThat(sources.get(1).table()).isEqualTo("AD_Process");
        assertThat(sources.get(1).where()).isEqualTo(Map.of("IsReport", "Y"));
        assertThat(DictionarySources.parse("{}")).isEmpty();
    }

    @Test
    void accessRulesByNameAndTable() {
        for (RagAccess.Rule rule : RagAccess.Rule.values()) {
            assertThat(RagAccess.Rule.of(rule.id())).isEqualTo(rule);
            assertThat(RagAccess.Rule.forTable(rule.tableName().toUpperCase())).isEqualTo(rule);
        }
        assertThat(RagAccess.Rule.of("field")).isNull();
        assertThat(RagAccess.Rule.of(null)).isNull();
        assertThat(RagAccess.Rule.forTable("C_Order")).isNull();
        assertThat(RagAccess.Rule.forTable(null)).isNull();
    }

    @Test
    void textOfAnObject() {
        List<TextColumn> columns = List.of(new TextColumn("Name", true), new TextColumn("Value", false),
            new TextColumn("Description", true), new TextColumn("Help", true));
        assertThat(ADMetadataIngestor.buildText("report", columns,
            Arrays.asList("Aging", "RV_Aging", " Open items by age ", null), null))
            .isEqualTo("Report: Aging\nCode: RV_Aging\nDescription: Open items by age\n");
        assertThat(ADMetadataIngestor.buildText("infowindow", columns.subList(0, 1), List.of("Product Info"),
            "M_Product")).isEqualTo("Info window: Product Info\nTable: M_Product\n");
        // a table: its first identifier is TableName
        assertThat(ADMetadataIngestor.buildText("table",
            List.of(new TextColumn("TableName", false), new TextColumn("Name", true)), List.of("C_Order", "Order"),
            null)).isEqualTo("Table: C_Order\nName: Order\n");
        assertThat(ADMetadataIngestor.buildText("window", columns.subList(0, 1), Arrays.asList((String) null),
            "C_Order")).as("no text, no detail").isEmpty();
    }

    @Test
    void selectReadsTranslationsOnlyOutsideTheBaseLanguage() {
        Source report = DictionarySources.BUILT_IN.get(2);
        List<TextColumn> columns = List.of(new TextColumn("Name", true), new TextColumn("Value", false));
        String base = ADMetadataIngestor.selectSql(report, columns, List.of("IsReport"), true);
        String translated = ADMetadataIngestor.selectSql(report, columns, List.of("IsReport"), false);

        assertThat(base).isEqualTo("SELECT o.AD_Process_ID, o.Name, o.Value, NULL FROM AD_Process o"
            + " WHERE o.IsActive = 'Y' AND o.AD_Client_ID = ? AND o.IsReport = ? ORDER BY o.AD_Process_ID");
        assertThat(translated).isEqualTo("SELECT o.AD_Process_ID, COALESCE(trl.Name, o.Name), o.Value, NULL"
            + " FROM AD_Process o LEFT JOIN AD_Process_Trl trl ON trl.AD_Process_ID = o.AD_Process_ID"
            + " AND trl.AD_Language = ? WHERE o.IsActive = 'Y' AND o.AD_Client_ID = ? AND o.IsReport = ?"
            + " ORDER BY o.AD_Process_ID");
        assertThat(ADMetadataIngestor.selectSql(DictionarySources.BUILT_IN.get(0), columns, List.of(), true))
            .as("a window names its main table").contains("FROM AD_Tab tab JOIN AD_Table tb");
    }

    @Test
    void findADEntityKinds() {
        assertThat(RagService.entityKind("Info Window")).isEqualTo("infowindow");
        assertThat(RagService.entityKind("info_window")).isEqualTo("infowindow");
        assertThat(RagService.entityKind("Report")).isEqualTo("report");
        assertThat(RagService.entityKind(null)).isNull();
        assertThat(RagService.entityKind(" ")).isNull();
        assertThat(RagService.entityKind("any")).isNull();
        // every built-in kind is its own name
        for (Source source : DictionarySources.BUILT_IN) {
            assertThat(RagService.entityKind(source.kind())).isEqualTo(source.kind());
        }
    }
}
