/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 2026 Cloudempiere                                            *
 * This program is free software; you can redistribute it and/or modify it    *
 * under the terms version 2 of the GNU General Public License as published   *
 * by the Free Software Foundation. This program is distributed in the hope   *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
 * See the GNU General Public License for more details.                       *
 * You should have received a copy of the GNU General Public License along    *
 * with this program; if not, write to the Free Software Foundation, Inc.,    *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
 *****************************************************************************/
package com.cloudempiere.ai.test.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Timestamp;
import java.util.List;
import java.util.Properties;

import org.compiere.model.MRole;
import org.compiere.model.MSysConfig;
import org.compiere.model.Query;
import org.compiere.model.X_AD_Column_Access;
import org.compiere.model.X_AD_Table_Access;
import org.compiere.util.CacheMgt;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.idempiere.test.AbstractTestCase;
import org.idempiere.test.DictionaryIDs;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.guardrails.SecurityViolationLog;
import com.cloudempiere.ai.guardrails.dto.GuardResult;
import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.provider.langchain4j.ERPTools;
import com.cloudempiere.ai.test.categories.IntegrationTest;

/**
 * The AI's data tools as a restricted role (CLD-2546): role Garden World User gets a table it may not open and a
 * column it may not see, committed for the test and removed after it (MRole reads access rules outside the test
 * transaction).
 */
@IntegrationTest
@DisplayName("AI data tools follow the role's table and column access")
class DataAccessRoleFilterTest extends AbstractTestCase {

    private static final int ROLE = DictionaryIDs.AD_Role.GARDEN_WORLD_USER.id;
    private static final String DENIED_TABLE = "C_Campaign";
    private static final String TABLE = "C_BPartner";
    private static final String HIDDEN_COLUMN = "SO_CreditLimit";

    private Timestamp start;
    /** IDs of the rules this test created: only these are removed, not the role's own rules */
    private String tableAccessUU;
    private String columnAccessUU;
    private MAIProvider provider;

    @BeforeEach
    void restrictRole() {
        start = new Timestamp(System.currentTimeMillis() - 1000);
        provider = new Query(Env.getCtx(), MAIProvider.Table_Name, "AD_Client_ID IN (0,?) AND IsActive='Y'", null)
            .setParameters(Env.getAD_Client_ID(Env.getCtx())).setOrderBy("AD_Client_ID DESC").first();
        assumeTrue(provider != null, "no active AI provider in the test database");
        cleanUp();

        X_AD_Table_Access table = new X_AD_Table_Access(Env.getCtx(), 0, null);
        table.setAD_Role_ID(ROLE);
        table.setAD_Table_ID(DB.getSQLValueEx(null, "SELECT AD_Table_ID FROM AD_Table WHERE TableName=?", DENIED_TABLE));
        table.setAccessTypeRule(X_AD_Table_Access.ACCESSTYPERULE_Accessing);
        table.setIsExclude(true);
        table.setIsReadOnly(false);
        table.saveEx();
        tableAccessUU = table.getAD_Table_Access_UU();

        X_AD_Column_Access column = new X_AD_Column_Access(Env.getCtx(), 0, null);
        column.setAD_Role_ID(ROLE);
        column.setAD_Table_ID(DB.getSQLValueEx(null, "SELECT AD_Table_ID FROM AD_Table WHERE TableName=?", TABLE));
        column.setAD_Column_ID(DB.getSQLValueEx(null, "SELECT c.AD_Column_ID FROM AD_Column c JOIN AD_Table t"
            + " ON (t.AD_Table_ID=c.AD_Table_ID) WHERE t.TableName=? AND c.ColumnName=?", TABLE, HIDDEN_COLUMN));
        column.setIsExclude(true);
        column.setIsReadOnly(false);
        column.saveEx();
        columnAccessUU = column.getAD_Column_Access_UU();

        MRole.get(Env.getCtx(), ROLE, Env.getAD_User_ID(Env.getCtx()), true); // reload the cached role
    }

    @AfterEach
    void cleanUp() {
        if (tableAccessUU != null) {
            DB.executeUpdateEx("DELETE FROM AD_Table_Access WHERE AD_Table_Access_UU=?", new Object[] { tableAccessUU },
                null);
            tableAccessUU = null;
        }
        if (columnAccessUU != null) {
            DB.executeUpdateEx("DELETE FROM AD_Column_Access WHERE AD_Column_Access_UU=?",
                new Object[] { columnAccessUU }, null);
            columnAccessUU = null;
        }
        DB.executeUpdateEx("DELETE FROM AD_SysConfig WHERE Name=? AND AD_Client_ID=?",
            new Object[] { ERPTools.SYSCONFIG_QUERY_DATABASE_ENABLED, Env.getAD_Client_ID(Env.getCtx()) }, null);
        if (start != null) {
            DB.executeUpdateEx("DELETE FROM AIG_SecurityViolation WHERE Created>=? AND AD_Role_ID=?",
                new Object[] { start, ROLE }, null);
            DB.executeUpdateEx("DELETE FROM AIG_QueryAudit WHERE Created>=? AND AD_Role_ID=?",
                new Object[] { start, ROLE }, null);
        }
        CacheMgt.get().reset(MSysConfig.Table_Name);
        MRole.get(Env.getCtx(), ROLE, Env.getAD_User_ID(Env.getCtx()), true);
    }

    private static Properties asRestrictedRole() {
        Properties ctx = new Properties();
        ctx.putAll(Env.getCtx());
        Env.setContext(ctx, Env.AD_ROLE_ID, ROLE);
        return ctx;
    }

    private ERPTools tools() {
        return new ERPTools(provider, asRestrictedRole());
    }

    @Test
    void listTablesLeavesOutATableTheRoleMayNotRead() {
        JSONArray tables = new JSONArray(tools().listTables("C_%"));
        List<String> names = new java.util.ArrayList<>();
        for (int i = 0; i < tables.length(); i++) {
            names.add(tables.getJSONObject(i).getString("tableName"));
        }
        assertThat(names).contains(TABLE).doesNotContain(DENIED_TABLE);
    }

    @Test
    void metadataOfADeniedTableIsNotFoundAndHiddenColumnsAreLeftOut() {
        JSONObject denied = new JSONObject(tools().getTableMetadata(DENIED_TABLE));
        assertThat(denied.optBoolean("error")).isTrue();

        String metadata = tools().getTableMetadata(TABLE);
        assertThat(metadata).contains("\"Name\"").doesNotContain(HIDDEN_COLUMN);
    }

    @Test
    void aQueryNamingAHiddenColumnOrUsingStarIsRefused() {
        assertThatThrownBy(() -> tools().queryDatabase("SELECT Name, " + HIDDEN_COLUMN + " FROM " + TABLE, 5, "test"))
            .isInstanceOf(SecurityException.class).hasMessageContaining(HIDDEN_COLUMN);
        assertThatThrownBy(() -> tools().queryDatabase("SELECT * FROM " + TABLE, 5, "test"))
            .isInstanceOf(SecurityException.class);

        String allowed = tools().queryDatabase("SELECT Name FROM " + TABLE, 5, "test");
        assertThat(new JSONObject(allowed).optBoolean("error")).as(allowed).isFalse();
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_QueryAudit WHERE Created>=? AND AD_Role_ID=?"
            + " AND AIGQueryStatus='P'", start, ROLE)).as("one audit row per refusal").isEqualTo(2);
        // each refusal is a security violation linked to its log row (ADR-048)
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_SecurityViolation v JOIN AIG_QueryAudit a"
            + " ON (a.AIG_QueryAudit_ID=v.AIG_QueryAudit_ID) WHERE v.Created>=? AND v.AD_Role_ID=?"
            + " AND v.AIGViolationSource=? AND a.AIGQueryStatus='P'", start, ROLE, SecurityViolationLog.QUERY))
            .isEqualTo(2);
    }

    @Test
    void aWholeRowCannotCarryAHiddenColumnOut() {
        assertThatThrownBy(() -> tools().queryDatabase("SELECT row_to_json(bp) FROM " + TABLE + " bp", 5, "test"))
            .isInstanceOf(SecurityException.class).hasMessageContaining("whole row");
        assertThatThrownBy(() -> tools().queryDatabase("SELECT to_jsonb(bp.*) FROM " + TABLE + " bp", 5, "test"))
            .isInstanceOf(SecurityException.class).hasMessageContaining("whole row");
    }

    @Test
    void lookupAndSearchListOnlyTheColumnsTheRoleMayRead() {
        int id = DictionaryIDs.C_BPartner.JOE_BLOCK.id;
        String record = tools().lookupRecord(TABLE, id);
        assertThat(record).as(record).contains("JoeBlock").doesNotContainIgnoringCase(HIDDEN_COLUMN);

        String found = tools().searchRecords(TABLE, "C_BPartner_ID=" + id, 5);
        assertThat(found).as(found).contains("JoeBlock").doesNotContainIgnoringCase(HIDDEN_COLUMN);
    }

    @Test
    void aTenantCanSwitchFreeSqlOff() {
        MSysConfig off = new MSysConfig(Env.getCtx(), 0, null);
        off.setName(ERPTools.SYSCONFIG_QUERY_DATABASE_ENABLED);
        off.setValue("N");
        off.setConfigurationLevel(MSysConfig.CONFIGURATIONLEVEL_Client);
        off.setAD_Org_ID(0); // a tenant setting: the lookup reads organization 0
        off.saveEx();
        CacheMgt.get().reset(MSysConfig.Table_Name);

        String answer = tools().queryDatabase("SELECT Name FROM " + TABLE, 5, "test");
        assertThat(new JSONObject(answer).getString("message")).contains("switched off");
        // free WHERE text is free SQL too
        String search = tools().searchRecords(TABLE, "IsActive='Y'", 5);
        assertThat(new JSONObject(search).getString("message")).contains("switched off");
    }

    @Test
    void aGuardrailRefusalIsAudited() {
        SecurityViolationLog.guardrail(asRestrictedRole(), provider.getAIG_Provider_ID(), SecurityViolationLog.INPUT,
            GuardResult.block("Input contains potentially harmful instructions", List.of("ignore previous"),
                "PROMPT_INJECTION"));
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_SecurityViolation WHERE Created>=?"
            + " AND AD_Role_ID=? AND AIGViolationSource=? AND AIGViolationType=? AND AD_User_ID=?"
            + " AND AIG_QueryAudit_ID IS NULL", start, ROLE, SecurityViolationLog.INPUT, "PROMPT_INJECTION",
            provider.getAD_User_ID())).as("AI user executes, login role refused").isEqualTo(1);
        // the guardrail refusal is no longer written to the query log
        assertThat(DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AIG_QueryAudit WHERE Created>=? AND AD_Role_ID=?",
            start, ROLE)).isZero();
    }
}
