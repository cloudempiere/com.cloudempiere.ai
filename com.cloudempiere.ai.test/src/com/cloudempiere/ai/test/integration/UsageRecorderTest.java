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

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

import org.compiere.model.Query;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.TimeUtil;
import org.idempiere.test.AbstractTestCase;
import org.idempiere.test.DictionaryIDs;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.model.I_AIG_UsageMetrics;
import com.cloudempiere.ai.model.MAIBudget;
import com.cloudempiere.ai.model.MAIModelPricing;
import com.cloudempiere.ai.model.MAIUsageMetrics;
import com.cloudempiere.ai.observability.ModelPrices;
import com.cloudempiere.ai.observability.UsageRecorder;
import com.cloudempiere.ai.test.categories.IntegrationTest;

/**
 * One AI request writes one {@code AIG_UsageMetrics} row priced from {@code AIG_ModelPricing}, and the user's budget
 * follows the stored rows (ADR-013, CLD-3135). Runs in the test transaction, which is rolled back.
 */
@IntegrationTest
@DisplayName("Usage recorder")
class UsageRecorderTest extends AbstractTestCase {

    @Test
    void oneRequestWritesOneRowPricedFromModelPricingAndUpdatesTheBudget() {
        String model = "cld3135-test-model";
        MAIModelPricing pricing = new MAIModelPricing(Env.getCtx(), 0, getTrxName());
        pricing.setModelName(model);
        pricing.setInputCostPerMToken(new BigDecimal("2"));
        pricing.setOutputCostPerMToken(new BigDecimal("10"));
        pricing.setC_Currency_ID(DictionaryIDs.C_Currency.USD.id);
        pricing.setValidFrom(new Timestamp(System.currentTimeMillis() - 86_400_000L));
        pricing.saveEx();
        int userId = Env.getAD_User_ID(Env.getCtx());
        MAIBudget budget = MAIBudget.createUserBudget(Env.getCtx(), userId, 10_000, 100_000, getTrxName());
        assertThat(budget).isNotNull();

        UsageRecorder.Usage usage = new UsageRecorder.Usage();
        usage.userId = userId;
        usage.roleId = Env.getAD_Role_ID(Env.getCtx());
        usage.agentName = "chat";
        usage.agentType = "SYNC";
        usage.requestType = "CHAT";
        usage.modelName = model + "-20261211";   // a pricing row prices every version of its model
        usage.sessionId = UUID.randomUUID().toString();
        usage.inputTokens = 1000;
        usage.outputTokens = 100;
        usage.latencyMs = 1234;
        usage.trxName = getTrxName();

        long usedBefore = usedToday(userId);

        long cost = UsageRecorder.record(Env.getCtx(), usage);

        // 1000 * 2 + 100 * 10 = 3000 microdollars
        assertThat(cost).isEqualTo(3000);
        List<MAIUsageMetrics> rows = new Query(Env.getCtx(), I_AIG_UsageMetrics.Table_Name, "SessionID=?",
            getTrxName()).setParameters(usage.sessionId).list();
        assertThat(rows).hasSize(1);
        MAIUsageMetrics row = rows.get(0);
        assertThat(row.getInputTokens()).isEqualTo(1000);
        assertThat(row.getOutputTokens()).isEqualTo(100);
        assertThat(row.getCostAmt()).isEqualTo(3000);
        assertThat(row.getModelName()).isEqualTo(usage.modelName);
        assertThat(row.getAD_User_ID()).isEqualTo(userId);
        assertThat(row.getAD_Client_ID()).isEqualTo(Env.getAD_Client_ID(Env.getCtx()));

        // the budget is the user's whole day in cents, rounded up: the rows before plus this one
        long usedAfter = usedToday(userId);
        assertThat(usedAfter - usedBefore).isEqualTo(3000);
        budget.load(getTrxName());
        assertThat(budget.getCurrentDailyAmt()).isEqualTo(ModelPrices.centsFromMicrodollars(usedAfter));
    }

    private long usedToday(int userId) {
        Timestamp today = TimeUtil.trunc(new Timestamp(System.currentTimeMillis()), TimeUtil.TRUNC_DAY);
        return DB.getSQLValueBDEx(getTrxName(), "SELECT COALESCE(SUM(CostAmt),0) FROM AIG_UsageMetrics"
            + " WHERE AD_Client_ID=? AND AD_User_ID=? AND RequestTimestamp>=?",
            Env.getAD_Client_ID(Env.getCtx()), userId, today).longValue();
    }
}
