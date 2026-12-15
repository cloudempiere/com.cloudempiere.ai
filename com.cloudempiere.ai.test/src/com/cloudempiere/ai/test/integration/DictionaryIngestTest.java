package com.cloudempiere.ai.test.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.adempiere.base.Service;
import org.adempiere.util.ProcessUtil;
import org.compiere.process.ProcessInfo;
import org.compiere.process.ProcessInfoParameter;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.Language;
import org.compiere.util.Trx;
import org.idempiere.test.AbstractTestCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.rag.IRagService;
import com.cloudempiere.ai.rag.RagAccess;
import com.cloudempiere.ai.rag.embedding.AIGEmbeddingStore;
import com.cloudempiere.ai.rag.embedding.UsageCountingEmbeddingModel;
import com.cloudempiere.ai.rag.ingest.ADMetadataIngestor;
import com.cloudempiere.ai.rag.ingest.ADMetadataIngestor.Select;
import com.cloudempiere.ai.rag.ingest.ADMetadataIngestor.TextColumn;
import com.cloudempiere.ai.rag.ingest.DictionarySources;
import com.cloudempiere.ai.rag.ingest.DictionarySources.Source;
import com.cloudempiere.ai.test.categories.IntegrationTest;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;

/**
 * Dictionary ingestion from the list of sources (ADR-072, CLD-3132), in Garden World: the tenant's own objects (its
 * workflows), every system language, an access rule per row, and a second run that embeds nothing. The ingestion
 * writes outside the test transaction; the rows it wrote are deleted after each test.
 */
@IntegrationTest
@DisplayName("Dictionary ingestion")
class DictionaryIngestTest extends AbstractTestCase {

    private static final int PROCESS_ID = 800177;
    private static final String SOURCE = "ad_metadata";

    private Timestamp start;
    private final AtomicInteger embedded = new AtomicInteger();

    /** A fixed vector, counting the texts it embeds */
    private final class CountingEmbeddingModel implements EmbeddingModel {
        @Override
        public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
            List<Embedding> out = new ArrayList<>();
            for (int s = 0; s < segments.size(); s++) {
                float[] v = new float[AIGEmbeddingStore.DEFAULT_DIMENSION];
                v[0] = 1f;
                out.add(Embedding.from(v));
                embedded.incrementAndGet();
            }
            return Response.from(out, new TokenUsage(segments.size(), 0));
        }

        @Override
        public int dimension() {
            return AIGEmbeddingStore.DEFAULT_DIMENSION;
        }

        @Override
        public String modelName() {
            return "fake-embed";
        }
    }

    @BeforeEach
    void setUp() {
        String type = DB.getSQLValueString(null, "SELECT format_type(atttypid, atttypmod) FROM pg_attribute"
            + " WHERE attrelid = to_regclass('aig_embedding') AND attname = 'embedding'");
        assumeTrue(("vector(" + AIGEmbeddingStore.DEFAULT_DIMENSION + ")").equals(type), "AIG_Embedding.Embedding is " + type);
        IRagService rag = Service.locator().locate(IRagService.class).getService();
        assumeTrue(rag != null && rag.isAvailable(), "RAG is off: " + (rag == null ? "no service" : rag.getUnavailableReason()));
        assumeTrue(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AD_Process WHERE AD_Process_ID=?", PROCESS_ID) == 1,
            "migration 202612120105_CLD-3136.sql not applied");
        assumeTrue(workflows() > 0, "the tenant has no workflows of its own");
        assumeTrue(rows(null) == 0, "the tenant has dictionary rows already");
        start = new Timestamp(System.currentTimeMillis() - 1000);
        UsageCountingEmbeddingModel.setTestModel(new CountingEmbeddingModel());
    }

    @AfterEach
    void cleanUp() {
        UsageCountingEmbeddingModel.setTestModel(null);
        if (start == null) {
            return;
        }
        DB.executeUpdateEx("DELETE FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=? AND Created>=?",
            new Object[] { SOURCE, Env.getAD_Client_ID(Env.getCtx()), start }, null);
        DB.executeUpdateEx("DELETE FROM AIG_UsageMetrics WHERE AgentName LIKE 'rag-%' AND ModelName='fake-embed'"
            + " AND Created>=?", new Object[] { start }, null);
    }

    private ProcessInfo run(boolean force) {
        ProcessInfo pi = new ProcessInfo("RAG Ingestion", PROCESS_ID, 0, 0);
        pi.setClassName("com.cloudempiere.ai.process.RagIngest");
        pi.setAD_Client_ID(Env.getAD_Client_ID(Env.getCtx()));
        pi.setAD_User_ID(Env.getAD_User_ID(Env.getCtx()));
        pi.setParameter(new ProcessInfoParameter[] {
            new ProcessInfoParameter("SourceType", SOURCE, null, null, null),
            new ProcessInfoParameter("IsForceRefresh", force ? "Y" : "N", null, null, null) });
        ProcessUtil.startJavaProcess(Env.getCtx(), pi, Trx.get(getTrxName(), false), false);
        return pi;
    }

    private int workflows() {
        return DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AD_Workflow WHERE IsActive='Y' AND AD_Client_ID=?",
            Env.getAD_Client_ID(Env.getCtx()));
    }

    /** @return the workflow rows in a language */
    private int workflowRows(String language) {
        return DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?"
            + " AND AD_Language=? AND Metadata->>'entity_type'='workflow'", SOURCE, Env.getAD_Client_ID(Env.getCtx()),
            language);
    }

    /** @param language null for every language */
    private int rows(String language) {
        return DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?"
            + " AND (CAST(? AS VARCHAR) IS NULL OR AD_Language=?)", SOURCE, Env.getAD_Client_ID(Env.getCtx()), language, language);
    }

    @Test
    void embedsTheTenantsObjectsWithTheirAccessRuleOnce() {
        ProcessInfo first = run(false);
        assertThat(first.isError()).as(first.getSummary()).isFalse();

        String base = Language.getBaseAD_Language();
        // Garden World owns workflows; any other kind it owns (CLD-3166 added list values, references, validation
        // rules) only has to carry its own rule
        assertThat(workflowRows(base)).as("one row per workflow in the base language").isEqualTo(workflows());
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?"
            + " AND Metadata->>'entity_type' = 'workflow' AND (Metadata->>'rag_access' <> 'workflow'"
            + " OR SourceTable <> 'AD_Workflow' OR TextSegment NOT LIKE 'Workflow: %')",
            SOURCE, Env.getAD_Client_ID(Env.getCtx()))).as("workflow rows without their rule").isZero();
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?"
            + " AND (Metadata->>'rag_access' IS NULL OR (Metadata->>'rag_access' IN ('field', 'column', 'listvalue')"
            + " AND Metadata->>'access_id' IS NULL))", SOURCE, Env.getAD_Client_ID(Env.getCtx())))
            .as("rows without their rule, or without the parent their rule checks").isZero();
        // a language gets a row only where its text differs from the base language's
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding e JOIN AIG_Embedding b"
            + " ON b.SourceType=e.SourceType AND b.AD_Client_ID=e.AD_Client_ID AND b.SourceID=e.SourceID"
            + " AND b.AD_Language=? WHERE e.SourceType=? AND e.AD_Client_ID=? AND e.AD_Language<>?"
            + " AND e.TextSegment=b.TextSegment", base, SOURCE, Env.getAD_Client_ID(Env.getCtx()), base))
            .as("translated rows equal to the base row").isZero();
        int rowsAfterFirst = rows(null);
        assertThat(embedded.get()).isEqualTo(rowsAfterFirst);

        embedded.set(0);
        ProcessInfo second = run(false);
        assertThat(second.isError()).as(second.getSummary()).isFalse();
        assertThat(embedded.get()).as("texts embedded again on an unchanged dictionary").isZero();
        assertThat(rows(null)).as("rows kept, none deleted").isEqualTo(rowsAfterFirst);

        ProcessInfo forced = run(true);
        assertThat(forced.isError()).as(forced.getSummary()).isFalse();
        assertThat(embedded.get()).as("a forced run embeds every row").isEqualTo(rowsAfterFirst);
    }

    @Test
    void rowsOfObjectsThatAreGoneAreDeleted() {
        run(false);
        int before = rows(null);
        // a row of an object that no longer exists, written before the run: another row ID, so no object writes it;
        // its object gets a new row in the next run
        DB.executeUpdateEx("UPDATE AIG_Embedding SET AIG_Embedding_UU=gen_random_uuid(), SourceID='-1',"
            + " Updated=Updated - INTERVAL '1 day'"
            + " WHERE AIG_Embedding_UU = (SELECT AIG_Embedding_UU FROM AIG_Embedding WHERE SourceType=?"
            + " AND AD_Client_ID=? ORDER BY SourceID LIMIT 1)", new Object[] { SOURCE, Env.getAD_Client_ID(Env.getCtx()) },
            null);
        run(false);
        assertThat(rows(null)).isEqualTo(before);
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND SourceID='-1'",
            SOURCE)).isZero();
    }

    @Test
    @DisplayName("The SELECT of every kind runs on the System dictionary, in the base language and a translated one (CLD-3166)")
    void everyKindsSelectRuns() throws SQLException {
        List<Source> sources = new ArrayList<>(DictionarySources.BUILT_IN);
        // off by default, so not in BUILT_IN: their SQL must work before a migration switches them on
        sources.add(new Source("field", RagAccess.Rule.FIELD, Map.of("IsDisplayed", "Y")));
        sources.add(new Source("column", RagAccess.Rule.COLUMN, Map.of()));
        for (Source source : sources) {
            List<TextColumn> columns = ADMetadataIngestor.textColumns(source.table());
            assertThat(columns).as(source.kind() + " has text columns").isNotEmpty();
            List<String> whereColumns = new ArrayList<>();
            List<Object> whereValues = new ArrayList<>();
            for (Map.Entry<String, String> w : source.where().entrySet()) {
                whereColumns.add(ADMetadataIngestor.dictionaryColumn(source.table(), w.getKey()));
                whereValues.add(w.getValue());
            }
            for (boolean base : new boolean[] { true, false }) {
                Select select = ADMetadataIngestor.selectSql(source, columns, whereColumns, base);
                int expectedColumns = 2 + ADMetadataIngestor.checkIds(source.rule()).size() + columns.size()
                    + ADMetadataIngestor.details(source.rule()).size();
                PreparedStatement pstmt = DB.prepareStatement(select.sql() + " LIMIT 5", getTrxName());
                ResultSet rs = null;
                try {
                    int p = 1;
                    for (int i = 0; i < select.languageParams(); i++) {
                        pstmt.setString(p++, "sk_SK");
                    }
                    pstmt.setInt(p++, 0);
                    for (Object value : whereValues) {
                        pstmt.setObject(p++, value);
                    }
                    rs = pstmt.executeQuery();
                    assertThat(rs.getMetaData().getColumnCount()).as(source.kind()).isEqualTo(expectedColumns);
                    int rows = 0;
                    while (rs.next()) {
                        rows++;
                        if (source.rule().byParent()) {
                            assertThat(rs.getInt(2)).as(source.kind() + " access_id").isPositive();
                        }
                    }
                    assertThat(rows).as(source.kind() + (base ? " base" : " sk_SK") + " rows").isPositive();
                } finally {
                    DB.close(rs, pstmt);
                }
            }
        }
    }

    @Test
    @DisplayName("A list value names the columns that use its list (CLD-3166)")
    void aListValueNamesItsColumns() {
        String usedBy = ADMetadataIngestor.details(RagAccess.Rule.LIST_VALUE).stream()
            .filter(d -> d.label().equals("Used by")).findFirst().orElseThrow().sql();
        int priorityList = DB.getSQLValueEx(getTrxName(), "SELECT c.AD_Reference_Value_ID FROM AD_Column c"
            + " JOIN AD_Table t ON t.AD_Table_ID = c.AD_Table_ID WHERE t.TableName = 'C_Order'"
            + " AND c.ColumnName = 'PriorityRule'");
        String text = DB.getSQLValueStringEx(getTrxName(), "SELECT " + usedBy + " FROM AD_Ref_List o"
            + " WHERE o.AD_Reference_ID = ? ORDER BY o.AD_Ref_List_ID LIMIT 1", priorityList);
        assertThat(text).contains("C_Order.PriorityRule (");
        assertThat(text.split(", ")).hasSizeLessThanOrEqualTo(5);
    }
}
