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

import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.compiere.model.MTable;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.idempiere.test.AbstractTestCase;
import org.idempiere.test.DictionaryIDs;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.rag.RagAccess;
import com.cloudempiere.ai.rag.embedding.AIGEmbeddingStore;
import com.cloudempiere.ai.test.categories.IntegrationTest;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;

/**
 * Store and search on AIG_Embedding with pgvector, tenant filter and role check (ADR-026, CLD-3136). Runs in the test
 * transaction, which is rolled back; skipped when the database has no vector(1024) column.
 */
@IntegrationTest
@DisplayName("AIG_Embedding store")
class AIGEmbeddingStoreTest extends AbstractTestCase {

    private static final int DIM = AIGEmbeddingStore.DEFAULT_DIMENSION;

    /** A unit vector along one axis: cosine similarity 1 with itself, 0 with the other axes. */
    private static Embedding axis(int i) {
        float[] v = new float[DIM];
        v[i] = 1f;
        return Embedding.from(v);
    }

    private static TextSegment chunk(String text, int clientId, String sourceTable, String sourceId) {
        return TextSegment.from(text, Metadata.from(Map.of(
            "ad_client_id", String.valueOf(clientId), "source_type", "test", "source_table", sourceTable,
            "source_id", sourceId, "title", text)));
    }

    @Test
    void storesAndFindsOnlyTheTenantsAndSystemChunks() {
        String type = DB.getSQLValueStringEx(getTrxName(), "SELECT format_type(atttypid, atttypmod) FROM pg_attribute"
            + " WHERE attrelid = to_regclass('aig_embedding') AND attname = 'embedding'");
        assumeTrue(("vector(" + DIM + ")").equals(type), "AIG_Embedding.Embedding is " + type);

        int clientId = Env.getAD_Client_ID(Env.getCtx());
        AIGEmbeddingStore store = new AIGEmbeddingStore(DIM, getTrxName());
        String own = store.add(axis(0), chunk("own tenant", clientId, "C_Order", "0"));
        String shared = store.add(axis(0), chunk("system", 0, "C_Order", "0"));
        store.add(axis(0), chunk("other tenant", clientId + 1000, "C_Order", "0"));
        store.add(axis(1), chunk("unrelated", clientId, "C_Order", "0"));

        List<EmbeddingMatch<TextSegment>> matches = store.search(EmbeddingSearchRequest.builder()
            .queryEmbedding(axis(0)).maxResults(10).minScore(0.9)
            .filter(metadataKey("ad_client_id").isIn(String.valueOf(clientId), "0")
                .and(metadataKey("source_type").isEqualTo("test")))
            .build()).matches();

        assertThat(matches).extracting(EmbeddingMatch::embeddingId).containsExactlyInAnyOrder(own, shared);
        assertThat(matches).allSatisfy(m -> assertThat(m.score()).isGreaterThan(0.99));
        assertThat(matches).extracting(m -> m.embedded().metadata().getString("title"))
            .containsExactlyInAnyOrder("own tenant", "system");
        assertThat(DB.getSQLValueEx(getTrxName(), "SELECT COUNT(*) FROM AIG_Embedding WHERE AIG_Embedding_UU::text=?"
            + " AND AD_Client_ID=? AND SourceTable='C_Order' AND TextSegmentHash IS NOT NULL", own, clientId)).isEqualTo(1);

        store.removeAll(metadataKey("source_type").isEqualTo("test"));
        assertThat(DB.getSQLValueEx(getTrxName(), "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType='test'")).isZero();
    }

    @Test
    void roleCheckFollowsTheSourceOfTheChunk() {
        assertThat(RagAccess.canRead(Env.getCtx(), Map.of("title", "no source"))).isTrue();
        assertThat(RagAccess.canRead(Env.getCtx(), Map.of("source_table", "C_Order"))).isTrue();
        assertThat(RagAccess.canRead(Env.getCtx(), Map.of("source_table", "No_Such_Table", "source_id", "1"))).isFalse();
        assertThat(RagAccess.canRead(Env.getCtx(), Map.of("source_table", "AD_Window", "source_id", "-1",
            "rag_access", "window"))).isFalse();
        String orderTable = String.valueOf(MTable.getTable_ID("C_Order"));
        assertThat(RagAccess.canRead(Env.getCtx(),
            Map.of("source_table", "AD_Table", "source_id", orderTable, "rag_access", "table"))).isTrue();
    }

    @Test
    void dictionaryRowsAreDeniedWithoutTheirOwnRule() {
        // ADR-072: a dictionary row is shown only through the rule of its table; rows written before carry none
        String orderTable = String.valueOf(MTable.getTable_ID("C_Order"));
        assertThat(RagAccess.canRead(Env.getCtx(), Map.of("source_table", "AD_Table", "source_id", orderTable)))
            .as("no rule").isFalse();
        assertThat(RagAccess.canRead(Env.getCtx(), Map.of("source_type", "ad_metadata", "source_table", "AD_Table",
            "source_id", orderTable, "rag_access", "field"))).as("unknown rule").isFalse();
        assertThat(RagAccess.canRead(Env.getCtx(), Map.of("source_table", "AD_Window", "source_id", orderTable,
            "rag_access", "table"))).as("the rule of another table").isFalse();
        assertThat(RagAccess.canRead(Env.getCtx(), Map.of("source_type", "ad_metadata", "title", "no source")))
            .as("a dictionary row without a source").isFalse();
    }

    @Test
    void aSecondWriteOfTheSameRecordReplacesItsRow() {
        String type = DB.getSQLValueStringEx(getTrxName(), "SELECT format_type(atttypid, atttypmod) FROM pg_attribute"
            + " WHERE attrelid = to_regclass('aig_embedding') AND attname = 'embedding'");
        assumeTrue(("vector(" + DIM + ")").equals(type), "AIG_Embedding.Embedding is " + type);

        int clientId = Env.getAD_Client_ID(Env.getCtx());
        AIGEmbeddingStore store = new AIGEmbeddingStore(DIM, getTrxName());
        String first = AIGEmbeddingStore.addBySource(store, axis(0), chunk("old text", clientId, "C_Order", "4711"));
        String second = AIGEmbeddingStore.addBySource(store, axis(1), chunk("new text", clientId, "C_Order", "4711"));
        String otherTenant = AIGEmbeddingStore.addBySource(store, axis(1), chunk("new text", 0, "C_Order", "4711"));

        assertThat(second).isEqualTo(first);
        assertThat(otherTenant).isNotEqualTo(first);
        assertThat(DB.getSQLValueStringEx(getTrxName(), "SELECT TextSegment FROM AIG_Embedding"
            + " WHERE SourceType='test' AND SourceID='4711' AND AD_Client_ID=?", clientId)).isEqualTo("new text");
        assertThat(DB.getSQLValueEx(getTrxName(), "SELECT COUNT(*) FROM AIG_Embedding WHERE SourceType='test'"
            + " AND SourceID='4711'")).isEqualTo(2);
    }

    /** The login context with another role and organization (the role cache is keyed by context) */
    private static Properties asRole(int roleId, int orgId) {
        Properties ctx = new Properties();
        ctx.putAll(Env.getCtx());
        Env.setContext(ctx, Env.AD_ROLE_ID, roleId);
        Env.setContext(ctx, Env.AD_ORG_ID, orgId);
        return ctx;
    }

    @Test
    void aRestrictedRoleIsRefusedWhatTheAdminMayRead() {
        Properties admin = asRole(DictionaryIDs.AD_Role.GARDEN_WORLD_ADMIN.id, DictionaryIDs.AD_Org.HQ.id);
        Properties user = asRole(DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id, DictionaryIDs.AD_Org.HQ.id);

        // Organization refusal is one core call (MRole.isOrgAccess); Garden World has no role that is refused an
        // organization (the User role reaches every store through the summary org Stores), so it is not shown here.
        Map<String, Object> ownOrg = Map.of("source_table", "K_Entry", "source_id", "0",
            "ad_org_id", String.valueOf(DictionaryIDs.AD_Org.HQ.id));
        assertThat(RagAccess.canRead(user, ownOrg)).isTrue();

        // Table refusal for reading comes only from explicit AD_Table_Access exclusions (MRole.isTableAccess allows
        // reading at any access level), which Garden World does not have.

        // a window only the admin role has
        int windowId = DB.getSQLValueEx(getTrxName(), "SELECT MIN(w.AD_Window_ID) FROM AD_Window w"
            + " WHERE w.IsActive='Y' AND EXISTS (SELECT 1 FROM AD_Window_Access a WHERE a.AD_Window_ID=w.AD_Window_ID"
            + " AND a.AD_Role_ID=? AND a.IsActive='Y') AND NOT EXISTS (SELECT 1 FROM AD_Window_Access a"
            + " WHERE a.AD_Window_ID=w.AD_Window_ID AND a.AD_Role_ID=? AND a.IsActive='Y')",
            DictionaryIDs.AD_Role.GARDEN_WORLD_ADMIN.id, DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id);
        assumeTrue(windowId > 0, "no window only the admin role has");
        Map<String, Object> window = Map.of("source_table", "AD_Window", "source_id", String.valueOf(windowId),
            "rag_access", "window");
        assertThat(RagAccess.canRead(admin, window)).isTrue();
        assertThat(RagAccess.canRead(user, window)).isFalse();

        // a process or report only the admin role has
        int processId = DB.getSQLValueEx(getTrxName(), "SELECT MIN(p.AD_Process_ID) FROM AD_Process p"
            + " WHERE p.IsActive='Y' AND EXISTS (SELECT 1 FROM AD_Process_Access a WHERE a.AD_Process_ID=p.AD_Process_ID"
            + " AND a.AD_Role_ID=? AND a.IsActive='Y') AND NOT EXISTS (SELECT 1 FROM AD_Process_Access a"
            + " WHERE a.AD_Process_ID=p.AD_Process_ID AND a.AD_Role_ID=? AND a.IsActive='Y')",
            DictionaryIDs.AD_Role.GARDEN_WORLD_ADMIN.id, DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id);
        assumeTrue(processId > 0, "no process only the admin role has");
        Map<String, Object> process = Map.of("source_table", "AD_Process", "source_id", String.valueOf(processId),
            "rag_access", "process");
        assertThat(RagAccess.canRead(admin, process)).isTrue();
        assertThat(RagAccess.canRead(user, process)).isFalse();
    }
}