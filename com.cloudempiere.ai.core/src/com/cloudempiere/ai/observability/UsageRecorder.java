/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 2025 Cloudempiere                                            *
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
package com.cloudempiere.ai.observability;

import java.util.Properties;

import org.compiere.util.CLogger;

import com.cloudempiere.ai.model.MAIBudget;
import com.cloudempiere.ai.model.MAIUsageMetrics;

/**
 * Writes one {@code AIG_UsageMetrics} row per AI request and brings the effective {@code AIG_Budget} up to date
 * from the stored rows, so {@link CostGuard} checks real numbers (ADR-013, CLD-3135). Used by every chat path:
 * streaming, synchronous chat and {@code execute}. Never throws: a failure is logged and the answer still goes out.
 */
public final class UsageRecorder {

    private static final CLogger log = CLogger.getCLogger(UsageRecorder.class);

    /** What one request used. */
    public static final class Usage {
        public int userId;
        public int roleId;
        public int providerId;
        public String agentName;
        public String agentType;
        public String requestType;
        public String modelName;
        public String sessionId;
        public long inputTokens;
        public long outputTokens;
        public long latencyMs;
        /** Transaction for the row and the budget; null = auto-commit, as the chat paths use. */
        public String trxName;
    }

    private UsageRecorder() {
    }

    /**
     * Record a request.
     *
     * @return the cost in microdollars, or -1 when nothing was recorded
     */
    public static long record(Properties ctx, Usage u) {
        try {
            ModelPrices.Rates rates = ModelPrices.forModel(ctx, u.providerId, u.modelName, u.trxName);
            long cost = ModelPrices.costMicrodollars(rates, u.inputTokens, u.outputTokens);
            MAIUsageMetrics row = MAIUsageMetrics.record(ctx, u.userId, u.roleId, u.providerId,
                u.agentName, u.agentType, u.modelName, toInt(u.inputTokens), toInt(u.outputTokens), toInt(cost),
                toInt(u.latencyMs), u.sessionId, u.requestType, u.trxName);
            if (row == null) {
                return -1;
            }
            MAIBudget budget = MAIBudget.getEffective(ctx, u.userId, null, u.trxName);
            if (budget != null) {
                budget.refreshFromUsage(u.trxName);
            }
            log.warning("[METRICS] " + u.requestType + " model=" + u.modelName + " tokens=" + u.inputTokens + "/"
                + u.outputTokens + " cost=$" + String.format("%.6f", cost / 1_000_000.0) + " (" + rates.source
                + ") latency=" + u.latencyMs + "ms");
            return cost;
        } catch (Exception e) {
            log.warning("[METRICS] Failed to record usage: " + e.getMessage());
            return -1;
        }
    }

    private static int toInt(long v) {
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, v));
    }
}
