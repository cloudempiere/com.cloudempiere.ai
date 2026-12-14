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
import com.cloudempiere.ai.rag.ingest.ADMetadataIngestor.Detail;
import com.cloudempiere.ai.rag.ingest.ADMetadataIngestor.Select;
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
    /** the newest migration that writes the schema */
    static final String SCRIPT = "202612142300_CLD-3166.sql";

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
            + "{\"kind\":\"message\",\"table\":\"AD_Message\"},"        // no access rule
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
        assertThat(RagAccess.Rule.of("message")).isNull();
        assertThat(RagAccess.Rule.of("field").byParent()).as("a field is checked by its window").isTrue();
        assertThat(RagAccess.Rule.of("reference").byParent()).isFalse();
        assertThat(RagAccess.Rule.of(null)).isNull();
        assertThat(RagAccess.Rule.forTable("C_Order")).isNull();
        assertThat(RagAccess.Rule.forTable(null)).isNull();
    }

    @Test
    void textOfAnObject() {
        List<TextColumn> columns = List.of(new TextColumn("Name", true), new TextColumn("Value", false),
            new TextColumn("Description", true), new TextColumn("Help", true));
        assertThat(ADMetadataIngestor.buildText("report", columns,
            Arrays.asList("Aging", "RV_Aging", " Open items by age ", null), List.of(), List.of()))
            .isEqualTo("Report: Aging\nCode: RV_Aging\nDescription: Open items by age\n");
        List<Detail> table = List.of(new Detail("Table", "x"));
        assertThat(ADMetadataIngestor.buildText("infowindow", columns.subList(0, 1), List.of("Product Info"), table,
            List.of("M_Product"))).isEqualTo("Info window: Product Info\nTable: M_Product\n");
        // a table: its first identifier is TableName
        assertThat(ADMetadataIngestor.buildText("table",
            List.of(new TextColumn("TableName", false), new TextColumn("Name", true)), List.of("C_Order", "Order"),
            List.of(), List.of())).isEqualTo("Table: C_Order\nName: Order\n");
        assertThat(ADMetadataIngestor.buildText("window", columns.subList(0, 1), Arrays.asList((String) null), table,
            List.of("C_Order"))).as("no text, no detail").isEmpty();
    }

    @Test
    void textOfAColumnSaysWhatItAllows() {
        List<Detail> details = ADMetadataIngestor.details(RagAccess.Rule.COLUMN);
        assertThat(details).extracting(Detail::label)
            .containsExactly("Table", "Type", "Values", "Validation", "Mandatory", "Default");
        assertThat(ADMetadataIngestor.buildText("column",
            List.of(new TextColumn("ColumnName", false), new TextColumn("Name", true), new TextColumn("Help", true)),
            List.of("PriorityRule", "Priority", "Priority of a document"), details,
            Arrays.asList("C_Order", "List", "_PriorityRule", null, "Yes", "5")))
            .isEqualTo("Column: PriorityRule\nName: Priority\nHelp: Priority of a document\nTable: C_Order\n"
                + "Type: List\nValues: _PriorityRule\nMandatory: Yes\nDefault: 5\n");
        assertThat(ADMetadataIngestor.kindLabel("listvalue")).isEqualTo("List value");
        assertThat(ADMetadataIngestor.kindLabel("validationrule")).isEqualTo("Validation rule");
        assertThat(ADMetadataIngestor.details(RagAccess.Rule.FIELD)).extracting(Detail::label)
            .containsExactly("Window", "Tab", "Column", "Description", "Help");
        assertThat(ADMetadataIngestor.details(RagAccess.Rule.LIST_VALUE)).extracting(Detail::label)
            .containsExactly("Code", "List", "Used by");
        // a field without help reads as if the help were its own
        assertThat(ADMetadataIngestor.buildText("field", List.of(new TextColumn("Name", true),
            new TextColumn("Help", true)), Arrays.asList("Priority", null),
            ADMetadataIngestor.details(RagAccess.Rule.FIELD),
            Arrays.asList("Sales Order", "Order", "C_Order.PriorityRule", null, "Priority of a document")))
            .isEqualTo("Field: Priority\nWindow: Sales Order\nTab: Order\nColumn: C_Order.PriorityRule\n"
                + "Help: Priority of a document\n");
    }

    @Test
    void rulesThatCheckTheParentReadItsId() {
        for (RagAccess.Rule rule : RagAccess.Rule.values()) {
            assertThat(ADMetadataIngestor.accessIdSql(rule) != null).as(rule.id()).isEqualTo(rule.byParent());
        }
        Source field = new Source("field", RagAccess.Rule.FIELD, Map.of("IsDisplayed", "Y"));
        Select base = ADMetadataIngestor.selectSql(field, List.of(new TextColumn("Name", true)),
            List.of("IsDisplayed"), true);
        assertThat(base.sql()).startsWith("SELECT o.AD_Field_ID, (SELECT tab.AD_Window_ID FROM AD_Tab tab"
            + " WHERE tab.AD_Tab_ID = o.AD_Tab_ID), o.AD_Column_ID, (SELECT c.AD_Table_ID FROM AD_Column c"
            + " WHERE c.AD_Column_ID = o.AD_Column_ID), o.Name, (SELECT w.Name")
            .as("fields of inactive tabs or windows are not read").contains("tab.IsActive = 'Y' AND w.IsActive = 'Y'");
        assertThat(base.languageParams()).isZero();
        // outside the base language: the window and tab names, then the field's own translation
        Select translated = ADMetadataIngestor.selectSql(field, List.of(new TextColumn("Name", true)),
            List.of("IsDisplayed"), false);
        // window, tab, the column's description and help, the field's _Trl join
        assertThat(translated.languageParams()).isEqualTo(5);
        assertThat(translated.sql()).as("the translated column help falls back to the base one, not COALESCE'd")
            .contains("THEN COALESCE((SELECT ct.Help FROM AD_Column_Trl ct")
            .doesNotContain("COALESCE(CASE WHEN COALESCE(trl.Help");
        assertThat(translated.sql()).contains("AD_Window_Trl wt").contains("AD_Tab_Trl tt")
            .contains("LEFT JOIN AD_Field_Trl trl");
        assertThat(translated.sql().indexOf("AD_Tab_Trl")).isLessThan(translated.sql().indexOf("LEFT JOIN"));
        assertThat(ADMetadataIngestor.checkIds(RagAccess.Rule.FIELD)).extracting(Detail::label)
            .containsExactly(RagAccess.COLUMN_ID, RagAccess.COLUMN_TABLE_ID);
        assertThat(ADMetadataIngestor.details(RagAccess.Rule.COLUMN).get(5).sql()).as("no @SQL= default")
            .contains("LIKE '@SQL=%' THEN NULL");
    }

    @Test
    void selectReadsTranslationsOnlyOutsideTheBaseLanguage() {
        Source report = DictionarySources.BUILT_IN.get(2);
        List<TextColumn> columns = List.of(new TextColumn("Name", true), new TextColumn("Value", false));
        String base = ADMetadataIngestor.selectSql(report, columns, List.of("IsReport"), true).sql();
        Select select = ADMetadataIngestor.selectSql(report, columns, List.of("IsReport"), false);
        String translated = select.sql();
        assertThat(select.languageParams()).isEqualTo(1);

        assertThat(base).isEqualTo("SELECT o.AD_Process_ID, NULL, o.Name, o.Value FROM AD_Process o"
            + " WHERE o.IsActive = 'Y' AND o.AD_Client_ID = ? AND o.IsReport = ? ORDER BY o.AD_Process_ID");
        assertThat(translated).isEqualTo("SELECT o.AD_Process_ID, NULL, COALESCE(trl.Name, o.Name), o.Value"
            + " FROM AD_Process o LEFT JOIN AD_Process_Trl trl ON trl.AD_Process_ID = o.AD_Process_ID"
            + " AND trl.AD_Language = ? WHERE o.IsActive = 'Y' AND o.AD_Client_ID = ? AND o.IsReport = ?"
            + " ORDER BY o.AD_Process_ID");
        assertThat(ADMetadataIngestor.selectSql(DictionarySources.BUILT_IN.get(0), columns, List.of(), true).sql())
            .as("a window names its main table").contains("FROM AD_Tab tab JOIN AD_Table tb");
    }

    @Test
    void findADEntityKinds() {
        assertThat(RagService.entityKind("Info Window")).isEqualTo("infowindow");
        assertThat(RagService.entityKind("info_window")).isEqualTo("infowindow");
        assertThat(RagService.entityKind("Report")).isEqualTo("report");
        assertThat(RagService.entityKind("List Value")).isEqualTo("listvalue");
        assertThat(RagService.entityKind("validation_rule")).isEqualTo("validationrule");
        assertThat(RagService.entityKind(null)).isNull();
        assertThat(RagService.entityKind(" ")).isNull();
        assertThat(RagService.entityKind("any")).isNull();
        // every built-in kind is its own name
        for (Source source : DictionarySources.BUILT_IN) {
            assertThat(RagService.entityKind(source.kind())).isEqualTo(source.kind());
        }
    }
}
