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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.compiere.model.Query;
import org.compiere.util.CLogger;
import org.compiere.util.Env;

import com.cloudempiere.ai.model.I_AIG_ModelPricing;
import com.cloudempiere.ai.model.MAIModelPricing;

/**
 * Token prices of AI models (ADR-013, CLD-3135): from {@code AIG_ModelPricing} only; the plugin holds no prices
 * (CLD-3145, ADR-070). A model without a row costs 0, with a warning, and budgets do not count it. Costs are in
 * microdollars (1 USD = 1,000,000), as {@code AIG_UsageMetrics.CostAmt} stores them.
 *
 * <p>Matching a pricing row: active, of the tenant or System (the tenant's wins on a tie), {@code ValidFrom} not in the future, the provider empty
 * or equal, and {@code ModelName} contained in the model ID, case ignored ({@code claude-sonnet-4} prices
 * {@code claude-sonnet-4-20250514} and {@code eu.anthropic.claude-sonnet-4-5-20250929-v1:0}). The longest name, then the latest {@code ValidFrom}, wins. Prices are taken as
 * USD per million tokens; {@code C_Currency_ID} is not converted.
 */
public final class ModelPrices {

    private static final CLogger log = CLogger.getCLogger(ModelPrices.class);

    /** Input and output price in USD per million tokens. */
    public static final class Rates {
        public final BigDecimal inputPerMillion;
        public final BigDecimal outputPerMillion;
        public final String source;

        public Rates(BigDecimal inputPerMillion, BigDecimal outputPerMillion, String source) {
            this.inputPerMillion = inputPerMillion != null ? inputPerMillion : BigDecimal.ZERO;
            this.outputPerMillion = outputPerMillion != null ? outputPerMillion : BigDecimal.ZERO;
            this.source = source;
        }
    }

    private ModelPrices() {
    }

    /**
     * Cost of a request in microdollars, rounded up, so a request never costs 0 when it used paid tokens.
     */
    public static long costMicrodollars(Rates rates, long inputTokens, long outputTokens) {
        // USD per million tokens = microdollars per token
        BigDecimal cost = rates.inputPerMillion.multiply(BigDecimal.valueOf(Math.max(0, inputTokens)))
            .add(rates.outputPerMillion.multiply(BigDecimal.valueOf(Math.max(0, outputTokens))));
        return cost.setScale(0, RoundingMode.CEILING).longValueExact();
    }

    /** No price: the model has no AIG_ModelPricing row */
    public static final String NO_PRICE = "no AIG_ModelPricing row";

    /** Models already reported without a price, so the log says it once per model */
    private static final Set<String> unpriced = ConcurrentHashMap.newKeySet();

    /**
     * Rates for a model: the best matching {@code AIG_ModelPricing} row, else 0 ({@link #NO_PRICE}).
     */
    public static Rates forModel(Properties ctx, int providerId, String modelName, String trxName) {
        if (modelName != null && !modelName.isEmpty()) {
            try {
                MAIModelPricing best = bestMatch(ctx, providerId, modelName, trxName);
                if (best != null) {
                    return new Rates(best.getInputCostPerMToken(), best.getOutputCostPerMToken(),
                        "AIG_ModelPricing " + best.getModelName());
                }
            } catch (Exception e) {
                log.warning("AIG_ModelPricing lookup failed for " + modelName + ": " + e.getMessage());
            }
        }
        if (modelName != null && unpriced.add(modelName)) {
            log.warning("No AIG_ModelPricing row matches model " + modelName + ": its tokens cost 0 and budgets do not"
                + " count them. Add a row in the AI Model Pricing window.");
        }
        return new Rates(BigDecimal.ZERO, BigDecimal.ZERO, NO_PRICE);
    }

    /**
     * @param rowName   {@code AIG_ModelPricing.ModelName}
     * @param modelName the model ID used
     * @return whether the row prices the model: its name is part of the ID, case ignored
     */
    public static boolean matches(String rowName, String modelName) {
        if (rowName == null || rowName.isBlank() || modelName == null) {
            return false;
        }
        return modelName.toLowerCase(Locale.ROOT).contains(rowName.trim().toLowerCase(Locale.ROOT));
    }

    private static MAIModelPricing bestMatch(Properties ctx, int providerId, String modelName, String trxName) {
        List<MAIModelPricing> rows = new Query(ctx, I_AIG_ModelPricing.Table_Name,
                "IsActive='Y' AND AD_Client_ID IN (0,?) AND (ValidFrom IS NULL OR ValidFrom<=?)"
                + " AND (COALESCE(AIG_Provider_ID,0)=0 OR AIG_Provider_ID=?)", trxName)
            .setParameters(Env.getAD_Client_ID(ctx), new Timestamp(System.currentTimeMillis()), providerId)
            .list();
        MAIModelPricing best = null;
        for (MAIModelPricing row : rows) {
            if (!matches(row.getModelName(), modelName)) {
                continue;
            }
            if (best == null || isBetter(row, best)) {
                best = row;
            }
        }
        return best;
    }

    private static boolean isBetter(MAIModelPricing a, MAIModelPricing b) {
        int la = a.getModelName().length();
        int lb = b.getModelName().length();
        if (la != lb) {
            return la > lb;
        }
        if (a.getAD_Client_ID() != b.getAD_Client_ID()) {
            return a.getAD_Client_ID() > b.getAD_Client_ID(); // the tenant's row before System's
        }
        Timestamp va = a.getValidFrom();
        Timestamp vb = b.getValidFrom();
        return va != null && (vb == null || va.after(vb));
    }

    /** Microdollars to whole cents, rounded up; budgets count in cents. */
    public static int centsFromMicrodollars(long microdollars) {
        if (microdollars <= 0) {
            return 0;
        }
        return (int) ((microdollars + 9_999) / 10_000);
    }
}
