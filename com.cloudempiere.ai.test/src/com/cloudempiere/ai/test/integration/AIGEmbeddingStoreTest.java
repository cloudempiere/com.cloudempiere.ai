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
import org.junit.jupiter.api.parallel.Isolated;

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
@Isolated // commits a column access exclusion for the Garden World user role and removes it again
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

    @Test
    @DisplayName("Fields, columns and list values are checked by their parent; references by their window (CLD-3166)")
    void partsOfTheDictionaryAreCheckedByWhatTheyBelongTo() {
        Properties admin = asRole(DictionaryIDs.AD_Role.GARDEN_WORLD_ADMIN.id, DictionaryIDs.AD_Org.HQ.id);
        Properties user = asRole(DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id, DictionaryIDs.AD_Org.HQ.id);

        // a field of a window only the admin role has: readable like its window
        int[] field = DB.getIDsEx(getTrxName(), "SELECT f.AD_Field_ID, tab.AD_Window_ID FROM AD_Field f"
            + " JOIN AD_Tab tab ON tab.AD_Tab_ID = f.AD_Tab_ID WHERE f.IsActive='Y' AND EXISTS (SELECT 1 FROM"
            + " AD_Window_Access a WHERE a.AD_Window_ID=tab.AD_Window_ID AND a.AD_Role_ID=? AND a.IsActive='Y')"
            + " AND NOT EXISTS (SELECT 1 FROM AD_Window_Access a WHERE a.AD_Window_ID=tab.AD_Window_ID"
            + " AND a.AD_Role_ID=? AND a.IsActive='Y') ORDER BY f.AD_Field_ID LIMIT 1",
            DictionaryIDs.AD_Role.GARDEN_WORLD_ADMIN.id, DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id);
        assumeTrue(field.length == 1, "no field of a window only the admin role has");
        int windowId = DB.getSQLValueEx(getTrxName(), "SELECT tab.AD_Window_ID FROM AD_Field f JOIN AD_Tab tab"
            + " ON tab.AD_Tab_ID = f.AD_Tab_ID WHERE f.AD_Field_ID=?", field[0]);
        int[] fieldColumn = DB.getIDsEx(getTrxName(), "SELECT f.AD_Column_ID FROM AD_Field f WHERE f.AD_Field_ID=?",
            field[0]);
        int fieldTable = DB.getSQLValueEx(getTrxName(), "SELECT AD_Table_ID FROM AD_Column WHERE AD_Column_ID=?",
            fieldColumn[0]);
        Map<String, Object> fieldRow = Map.of("source_table", "AD_Field", "source_id", String.valueOf(field[0]),
            "rag_access", "field", "access_id", String.valueOf(windowId),
            RagAccess.COLUMN_ID, String.valueOf(fieldColumn[0]), RagAccess.COLUMN_TABLE_ID, String.valueOf(fieldTable));
        assertThat(RagAccess.canRead(admin, fieldRow)).isTrue();
        assertThat(RagAccess.canRead(user, fieldRow)).isFalse();
        // without the window it belongs to, or without its column, nobody reads it
        assertThat(RagAccess.canRead(admin, Map.of("source_table", "AD_Field", "source_id", String.valueOf(field[0]),
            "rag_access", "field", RagAccess.COLUMN_ID, String.valueOf(fieldColumn[0]), RagAccess.COLUMN_TABLE_ID,
            String.valueOf(fieldTable)))).isFalse();
        assertThat(RagAccess.canRead(admin, Map.of("source_table", "AD_Field", "source_id", String.valueOf(field[0]),
            "rag_access", "field", "access_id", String.valueOf(windowId)))).isFalse();

        // a column of C_Order: both roles read the table
        int orderTable = MTable.getTable_ID("C_Order");
        int column = DB.getSQLValueEx(getTrxName(), "SELECT AD_Column_ID FROM AD_Column WHERE AD_Table_ID=?"
            + " AND ColumnName='PriorityRule'", orderTable);
        Map<String, Object> columnRow = Map.of("source_table", "AD_Column", "source_id", String.valueOf(column),
            "rag_access", "column", "access_id", String.valueOf(orderTable));
        assertThat(RagAccess.canRead(user, columnRow)).isTrue();
        // a column row may not borrow the rule of another table
        assertThat(RagAccess.canRead(user, Map.of("source_table", "AD_Table", "source_id", String.valueOf(column),
            "rag_access", "column", "access_id", String.valueOf(orderTable)))).isFalse();

        // a value of the priority list: readable through C_Order.PriorityRule
        int priorityList = DB.getSQLValueEx(getTrxName(), "SELECT AD_Reference_Value_ID FROM AD_Column"
            + " WHERE AD_Column_ID=?", column);
        int value = DB.getSQLValueEx(getTrxName(), "SELECT MIN(AD_Ref_List_ID) FROM AD_Ref_List"
            + " WHERE AD_Reference_ID=?", priorityList);
        assertThat(RagAccess.canRead(user, Map.of("source_table", "AD_Ref_List", "source_id", String.valueOf(value),
            "rag_access", "listvalue", "access_id", String.valueOf(priorityList)))).isTrue();
        // a list no column uses: nobody reads its values
        int unusedList = DB.getSQLValueEx(getTrxName(), "SELECT MIN(r.AD_Reference_ID) FROM AD_Reference r"
            + " WHERE r.ValidationType='L' AND NOT EXISTS (SELECT 1 FROM AD_Column c"
            + " WHERE c.AD_Reference_Value_ID=r.AD_Reference_ID AND c.IsActive='Y')");
        assumeTrue(unusedList > 0, "every list is used by a column");
        assertThat(RagAccess.canRead(admin, Map.of("source_table", "AD_Ref_List", "source_id", String.valueOf(value),
            "rag_access", "listvalue", "access_id", String.valueOf(unusedList)))).as("unused list").isFalse();

        // references: only a role with the Reference window (System)
        int reference = DB.getSQLValueEx(getTrxName(), "SELECT MIN(AD_Reference_ID) FROM AD_Reference");
        Map<String, Object> referenceRow = Map.of("source_table", "AD_Reference", "source_id",
            String.valueOf(reference), "rag_access", "reference");
        Properties system = asRole(0, 0);
        Env.setContext(system, Env.AD_CLIENT_ID, 0);
        assertThat(RagAccess.canRead(system, referenceRow)).as("System").isTrue();
        // the tenant user reads them only with the window: not in the seed, but a database can grant it (CLD-3187)
        org.compiere.model.MRole userRole = org.compiere.model.MRole.getDefault(user, false);
        assertThat(RagAccess.canRead(user, referenceRow)).as("tenant user")
            .isEqualTo(userRole.getWindowAccess(MTable.get(Env.getCtx(), "AD_Reference").getAD_Window_ID()) != null);
        int valRule = DB.getSQLValueEx(getTrxName(), "SELECT MIN(AD_Val_Rule_ID) FROM AD_Val_Rule");
        Map<String, Object> valRuleRow = Map.of("source_table", "AD_Val_Rule", "source_id", String.valueOf(valRule),
            "rag_access", "validationrule");
        assertThat(RagAccess.canRead(system, valRuleRow)).as("System").isTrue();
        assertThat(RagAccess.canRead(user, valRuleRow)).as("tenant user")
            .isEqualTo(userRole.getWindowAccess(MTable.get(Env.getCtx(), "AD_Val_Rule").getAD_Window_ID()) != null);
    }

    @Test
    @DisplayName("A column the role may not read hides its column and field rows (ADR-067, CLD-3166)")
    void aColumnWithoutColumnAccessIsNotFound() {
        int orderTable = MTable.getTable_ID("C_Order");
        int column = DB.getSQLValueEx(getTrxName(), "SELECT AD_Column_ID FROM AD_Column WHERE AD_Table_ID=?"
            + " AND ColumnName='PriorityRule'", orderTable);
        // exclude the column for the Garden World user role. MRole reads column access outside the test
        // transaction, so the exclusion is committed and removed afterwards; the role cache hands out copies, so the
        // cached role is reloaded, not the test's copy (CLD-3187).
        int roleId = DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id;
        org.compiere.model.X_AD_Column_Access access = new org.compiere.model.X_AD_Column_Access(Env.getCtx(), 0,
            null);
        access.setAD_Role_ID(roleId);
        access.setAD_Table_ID(orderTable);
        access.setAD_Column_ID(column);
        access.setIsExclude(true);
        access.setIsReadOnly(false);
        access.saveEx();
        Properties user = asRole(roleId, DictionaryIDs.AD_Org.HQ.id);
        int userId = Env.getAD_User_ID(Env.getCtx());
        try {
            org.compiere.model.MRole.get(Env.getCtx(), roleId, userId, true);

            assertThat(RagAccess.canRead(user, Map.of("source_table", "AD_Column", "source_id",
                String.valueOf(column), "rag_access", "column", "access_id", String.valueOf(orderTable))))
                .as("column").isFalse();
            int field = DB.getSQLValueEx(getTrxName(), "SELECT MIN(AD_Field_ID) FROM AD_Field WHERE AD_Column_ID=?",
                column);
            int window = DB.getSQLValueEx(getTrxName(), "SELECT tab.AD_Window_ID FROM AD_Field f JOIN AD_Tab tab"
                + " ON tab.AD_Tab_ID=f.AD_Tab_ID WHERE f.AD_Field_ID=?", field);
            assertThat(RagAccess.canRead(user, Map.of("source_table", "AD_Field", "source_id", String.valueOf(field),
                "rag_access", "field", "access_id", String.valueOf(window), RagAccess.COLUMN_ID, String.valueOf(column),
                RagAccess.COLUMN_TABLE_ID, String.valueOf(orderTable)))).as("field").isFalse();
        } finally {
            access.deleteEx(true);
            org.compiere.model.MRole.get(Env.getCtx(), roleId, userId, true);
        }
    }
}
