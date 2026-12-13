/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                      *
 * Copyright (C) Cloudempiere, Inc. All Rights Reserved.                     *
 * This program is free software; you can redistribute it and/or modify it   *
 * under the terms version 2 of the GNU General Public License as published  *
 * by the Free Software Foundation. This program is distributed in the hope  *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied*
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.          *
 * See the GNU General Public License for more details.                      *
 * You should have received a copy of the GNU General Public License along   *
 * with this program; if not, write to the Free Software Foundation, Inc.,   *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                    *
 *****************************************************************************/
package com.cloudempiere.ai.test.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.adempiere.base.Service;
import org.adempiere.util.ProcessUtil;
import org.compiere.process.ProcessInfo;
import org.compiere.process.ProcessInfoParameter;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.Trx;
import org.idempiere.test.AbstractTestCase;
import org.idempiere.test.DictionaryIDs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.rag.IRagService;
import com.cloudempiere.ai.rag.dto.SearchResult;
import com.cloudempiere.ai.rag.embedding.AIGEmbeddingStore;
import com.cloudempiere.ai.rag.embedding.IEmbeddingStoreProvider;
import com.cloudempiere.ai.rag.embedding.IEmbeddingTriggerService;
import com.cloudempiere.ai.rag.embedding.UsageCountingEmbeddingModel;
import com.cloudempiere.ai.test.categories.IntegrationTest;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;

/**
 * The RAG Ingestion process (AD_Process 800177) fills AIG_Embedding for the logged-in tenant and records the
 * embedding tokens (CLD-3136). A fake embedding model replaces the provider, so no embedding service is called.
 *
 * <p>The store writes outside the test transaction (as in production), so the rows this test makes are deleted
 * afterwards. Skipped when the database has no vector(1024) column or RAG is off.
 */
@IntegrationTest
@DisplayName("RAG Ingestion process")
class RagIngestTest extends AbstractTestCase {

    private static final int PROCESS_ID = 800177;
    private static final int TOKENS_PER_CALL = 7;
    private static final String SOURCE = "knowledge_entry";
    /** Offset to a tenant id that does not exist, for the isolation check */
    private static final int OTHER_TENANT = 1000;

    private Timestamp start;

    /** Deterministic vectors from the text, a fixed token count per call */
    private static final class FakeEmbeddingModel implements EmbeddingModel {
        @Override
        public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
            List<Embedding> out = new ArrayList<>();
            for (TextSegment s : segments) {
                float[] v = new float[AIGEmbeddingStore.DEFAULT_DIMENSION];
                byte[] b = s.text().getBytes(StandardCharsets.UTF_8);
                for (int i = 0; i < b.length; i++) {
                    v[(i * 31 + b[i]) % v.length] += 1f;
                }
                v[0] += 1f; // never all zero
                out.add(Embedding.from(v));
            }
            return Response.from(out, new TokenUsage(TOKENS_PER_CALL * segments.size(), 0));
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
        start = new Timestamp(System.currentTimeMillis() - 1000);
        UsageCountingEmbeddingModel.setTestModel(new FakeEmbeddingModel());
    }

    @AfterEach
    void cleanUp() {
        UsageCountingEmbeddingModel.setTestModel(null);
        if (start == null) {
            return;
        }
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        DB.executeUpdateEx("DELETE FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID IN (?,?) AND Created>=?",
            new Object[] { SOURCE, clientId, clientId + OTHER_TENANT, start }, null);
        DB.executeUpdateEx("DELETE FROM AIG_UsageMetrics WHERE AgentName LIKE 'rag-%' AND ModelName='fake-embed'"
            + " AND Created>=?", new Object[] { start }, null);
    }

    private ProcessInfo run(String sourceType, boolean force) {
        ProcessInfo pi = new ProcessInfo("RAG Ingestion", PROCESS_ID, 0, 0);
        pi.setClassName("com.cloudempiere.ai.process.RagIngest");
        pi.setAD_Client_ID(Env.getAD_Client_ID(Env.getCtx()));
        pi.setAD_User_ID(Env.getAD_User_ID(Env.getCtx()));
        pi.setParameter(new ProcessInfoParameter[] {
            new ProcessInfoParameter("SourceType", sourceType, null, null, null),
            new ProcessInfoParameter("IsForceRefresh", force ? "Y" : "N", null, null, null) });
        ProcessUtil.startJavaProcess(Env.getCtx(), pi, Trx.get(getTrxName(), false), false);
        return pi;
    }

    private int rows(int clientId) {
        return DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?",
            SOURCE, clientId);
    }

    @Test
    void embedsTheTenantsKnowledgeEntriesOnceAndRecordsTheTokens() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        int entries = DB.getSQLValueEx(null, "SELECT COUNT(*) FROM K_Entry WHERE IsActive='Y' AND AD_Client_ID=?",
            clientId);
        assumeTrue(entries > 0, "no knowledge entries in the test tenant");

        ProcessInfo first = run(SOURCE, true);
        assertThat(first.isError()).as(first.getSummary()).isFalse();
        assertThat(rows(clientId)).isEqualTo(entries);
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?"
            + " AND SourceTable='K_Entry' AND (Metadata::jsonb->>'ad_org_id') IS NOT NULL", SOURCE, clientId)).isEqualTo(entries);
        // entries carry no language: their rows are in the tenant's (CLD-3132)
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?"
            + " AND AD_Language=?", SOURCE, clientId, AIGEmbeddingStore.tenantLanguage(Env.getCtx(), clientId)))
            .isEqualTo(entries);

        // a second full run replaces the rows: one row per entry, not two
        ProcessInfo second = run(SOURCE, true);
        assertThat(second.isError()).as(second.getSummary()).isFalse();
        assertThat(rows(clientId)).isEqualTo(entries);

        // one usage row per run, with the embedded tokens
        List<Object> tokens = new ArrayList<>();
        for (List<Object> r : DB.getSQLArrayObjectsEx(null, "SELECT InputTokens FROM AIG_UsageMetrics WHERE AgentName=?"
            + " AND ModelName='fake-embed' AND Created>=? ORDER BY Created", "rag-ingest:" + SOURCE, start)) {
            tokens.add(((Number) r.get(0)).intValue());
        }
        assertThat(tokens).containsExactly(TOKENS_PER_CALL * entries, TOKENS_PER_CALL * entries);
    }

    @Test
    void aPlainRunEmbedsEntriesSavedBeforeTheLastSave() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        int entries = DB.getSQLValueEx(null, "SELECT COUNT(*) FROM K_Entry WHERE IsActive='Y' AND AD_Client_ID=?",
            clientId);
        assumeTrue(entries > 1, "fewer than two knowledge entries in the test tenant");
        int newest = DB.getSQLValueEx(null, "SELECT MAX(K_Entry_ID) FROM K_Entry WHERE IsActive='Y' AND AD_Client_ID=?",
            clientId);

        // one entry saved (and embedded) after the deploy, the older ones never
        IEmbeddingTriggerService trigger = Service.locator().locate(IEmbeddingTriggerService.class).getService();
        assertThat(trigger.addOrUpdateEmbedding(Env.getCtx(), clientId, 0, SOURCE, String.valueOf(newest), "K_Entry",
            "saved entry", "saved", null).isSuccess()).isTrue();
        assertThat(rows(clientId)).isEqualTo(1);

        ProcessInfo run = run(SOURCE, false);
        assertThat(run.isError()).as(run.getSummary()).isFalse();
        assertThat(rows(clientId)).isEqualTo(entries);
    }

    @Test
    void aPlainRunReplacesARowWithoutLanguage() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        int entries = DB.getSQLValueEx(null, "SELECT COUNT(*) FROM K_Entry WHERE IsActive='Y' AND AD_Client_ID=?",
            clientId);
        assumeTrue(entries > 0, "no knowledge entries in the test tenant");
        int newest = DB.getSQLValueEx(null, "SELECT MAX(K_Entry_ID) FROM K_Entry WHERE IsActive='Y' AND AD_Client_ID=?",
            clientId);

        // a row as the ingestion wrote it before CLD-3132: no language
        TextSegment old = TextSegment.from("old entry", Metadata.from(Map.of("source_type", SOURCE, "source_table",
            "K_Entry", "source_id", String.valueOf(newest), "ad_client_id", String.valueOf(clientId))));
        IEmbeddingStoreProvider provider = Service.locator().locate(IEmbeddingStoreProvider.class).getService();
        AIGEmbeddingStore.addBySource(provider.getStore(), new FakeEmbeddingModel().embed(old).content(), old);
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?"
            + " AND SourceID=? AND AD_Language IS NULL", SOURCE, clientId, String.valueOf(newest))).isEqualTo(1);

        ProcessInfo run = run(SOURCE, false);
        assertThat(run.isError()).as(run.getSummary()).isFalse();
        assertThat(rows(clientId)).isEqualTo(entries);
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?"
            + " AND AD_Language IS NULL", SOURCE, clientId)).isZero();
    }

    @Test
    void theSearchPrefersTheUsersLanguageAndFillsUpWithOthers() {
        Properties ctx = Env.getCtx();
        int clientId = Env.getAD_Client_ID(ctx);
        String mine = Env.getAD_Language(ctx);
        String other = DB.getSQLValueString(null, "SELECT MIN(AD_Language) FROM AD_Language WHERE AD_Language<>?", mine);
        assumeTrue(other != null, "only one language");
        String text = "CLD-3132 language search " + start.getTime();
        IEmbeddingTriggerService trigger = Service.locator().locate(IEmbeddingTriggerService.class).getService();

        // record 999990 in both languages, record 999991 only in the other one
        assertThat(trigger.addOrUpdateEmbedding(ctx, clientId, 0, SOURCE, "999990", "K_Entry", text, "both", other)
            .isSuccess()).isTrue();
        assertThat(trigger.addOrUpdateEmbedding(ctx, clientId, 0, SOURCE, "999990", "K_Entry", text, "both", mine)
            .isSuccess()).isTrue();
        assertThat(trigger.addOrUpdateEmbedding(ctx, clientId, 0, SOURCE, "999991", "K_Entry", text, "other only",
            other).isSuccess()).isTrue();
        // saving one language keeps the other language's row
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND AD_Client_ID=?"
            + " AND SourceID='999990'", SOURCE, clientId)).isEqualTo(2);

        IRagService rag = Service.locator().locate(IRagService.class).getService();
        List<SearchResult> found = rag.search(ctx, text, SOURCE, 5).stream()
            .filter(r -> r.getSourceId().startsWith("99999")).toList();
        assertThat(found).extracting(SearchResult::getSourceId).containsExactly("999990", "999991");
        assertThat(found.get(0).getMetadata().get("ad_language")).isEqualTo(mine);
        assertThat(found.get(1).getMetadata().get("ad_language")).isEqualTo(other);
    }

    @Test
    void movingARecordToAnotherOrganizationMovesItsRow() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        int hq = DictionaryIDs.AD_Org.HQ.id;
        int storeCentral = DictionaryIDs.AD_Org.STORE_CENTRAL.id;
        String text = "CLD-3136 moved entry " + start.getTime();
        IEmbeddingTriggerService trigger = Service.locator().locate(IEmbeddingTriggerService.class).getService();

        assertThat(trigger.addOrUpdateEmbedding(Env.getCtx(), clientId, hq, SOURCE, "999997", "K_Entry", text, "moved",
            null).isSuccess()).isTrue();
        // same text, other organization: the search filters on the organization, so the save must not be skipped
        assertThat(trigger.addOrUpdateEmbedding(Env.getCtx(), clientId, storeCentral, SOURCE, "999997", "K_Entry", text,
            "moved", null).isSuccess()).isTrue();

        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND SourceID='999997'"
            + " AND AD_Client_ID=? AND AD_Org_ID=? AND (Metadata::jsonb->>'ad_org_id')=?", SOURCE, clientId, storeCentral,
            String.valueOf(storeCentral))).isEqualTo(1);
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND SourceID='999997'"
            + " AND AD_Client_ID=?", SOURCE, clientId)).isEqualTo(1);
    }

    @Test
    void anUnknownSourceTypeFailsAndNamesTheRegisteredOnes() {
        ProcessInfo pi = run("no_such_source", false);
        assertThat(pi.isError()).isTrue();
        assertThat(pi.getSummary()).contains("no_such_source").contains("ad_metadata").contains(SOURCE);
    }

    @Test
    void aSavedRecordKeepsItsOrganizationAndSearchHidesWhatTheRoleCannotRead() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        int storeCentral = DictionaryIDs.AD_Org.STORE_CENTRAL.id;
        String text = "CLD-3136 restricted knowledge " + start.getTime();
        IEmbeddingTriggerService trigger = Service.locator().locate(IEmbeddingTriggerService.class).getService();
        assertThat(trigger).isNotNull();

        // saved by a user logged in to HQ: the row must carry the entry's organization, not the login's
        assertThat(trigger.addOrUpdateEmbedding(Env.getCtx(), clientId, storeCentral, SOURCE, "999999", "K_Entry", text,
            "restricted", null).isSuccess()).isTrue();
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType=? AND SourceID='999999'"
            + " AND AD_Client_ID=? AND AD_Org_ID=?", SOURCE, clientId, storeCentral)).isEqualTo(1);

        // a chunk about a window only the admin role may open
        int windowId = DB.getSQLValueEx(null, "SELECT MIN(w.AD_Window_ID) FROM AD_Window w WHERE w.IsActive='Y'"
            + " AND EXISTS (SELECT 1 FROM AD_Window_Access a WHERE a.AD_Window_ID=w.AD_Window_ID AND a.AD_Role_ID=?"
            + " AND a.IsActive='Y') AND NOT EXISTS (SELECT 1 FROM AD_Window_Access a WHERE a.AD_Window_ID=w.AD_Window_ID"
            + " AND a.AD_Role_ID=? AND a.IsActive='Y')",
            DictionaryIDs.AD_Role.GARDEN_WORLD_ADMIN.id, DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id);
        assumeTrue(windowId > 0, "no window only the admin role has");
        String hidden = "CLD-3136 admin window " + start.getTime();
        assertThat(trigger.addOrUpdateEmbedding(Env.getCtx(), clientId, 0, SOURCE, String.valueOf(windowId),
            "AD_Window", hidden, "admin window", null).isSuccess()).isTrue();

        IRagService rag = Service.locator().locate(IRagService.class).getService();
        assertThat(rag.search(asRole(DictionaryIDs.AD_Role.GARDEN_WORLD_ADMIN.id), hidden, SOURCE, 5))
            .extracting(r -> String.valueOf(r.getMetadata().get("source_table"))).contains("AD_Window");
        assertThat(rag.search(asRole(DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id), hidden, SOURCE, 5))
            .extracting(r -> String.valueOf(r.getMetadata().get("source_table"))).doesNotContain("AD_Window");
        assertThat(rag.search(asRole(DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id), text, SOURCE, 5))
            .extracting(r -> String.valueOf(r.getMetadata().get("source_id"))).contains("999999");

        // the same text in another tenant: never returned to this tenant
        String foreign = "CLD-3136 other tenant " + start.getTime();
        assertThat(trigger.addOrUpdateEmbedding(Env.getCtx(), clientId + OTHER_TENANT, 0, SOURCE, "999998", "K_Entry",
            foreign, "foreign", null).isSuccess()).isTrue();
        assertThat(rag.search(asRole(DictionaryIDs.AD_Role.GARDEN_WORLD_ADMIN.id), foreign, SOURCE, 5))
            .extracting(r -> String.valueOf(r.getMetadata().get("source_id"))).doesNotContain("999998");
    }

    private static Properties asRole(int roleId) {
        Properties ctx = new Properties();
        ctx.putAll(Env.getCtx());
        Env.setContext(ctx, Env.AD_ROLE_ID, roleId);
        Env.setContext(ctx, Env.AD_ORG_ID, DictionaryIDs.AD_Org.HQ.id);
        return ctx;
    }
}