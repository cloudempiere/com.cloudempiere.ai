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

import org.compiere.model.Query;
import org.compiere.util.CLogger;
import org.compiere.util.Env;

import com.cloudempiere.ai.model.I_AIG_ModelPricing;
import com.cloudempiere.ai.model.MAIModelPricing;

/**
 * Token prices of AI models (ADR-013, CLD-3135): from {@code AIG_ModelPricing} when a row matches, else built-in
 * list prices. Costs are in microdollars (1 USD = 1,000,000), as {@code AIG_UsageMetrics.CostAmt} stores them.
 *
 * <p>Matching a pricing row: active, of the tenant or System (the tenant's wins on a tie), {@code ValidFrom} not in the future, the provider empty
 * or equal, and {@code ModelName} equal to the model or a prefix of it ({@code claude-sonnet-4} prices
 * {@code claude-sonnet-4-20250514}). The longest name, then the latest {@code ValidFrom}, wins. Prices are taken as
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

    /**
     * Built-in list prices (USD per million tokens) for when no {@code AIG_ModelPricing} row matches; the values
     * {@code AIService} had hard-coded before CLD-3135.
     */
    public static Rates defaultRates(String modelName) {
        String m = modelName == null ? "" : modelName.toLowerCase(Locale.ROOT);
        if (m.contains("embed")) {
            // Bedrock Titan text embeddings v2, OpenAI text-embedding-3-small: input only (CLD-3136)
            return rates("0.02", "0");
        } else if (m.contains("opus-5-5")) {
            // Claude 5.5, Anthropic API list prices (CLD-3145); also matches Bedrock IDs such as global.anthropic.claude-opus-5-5
            return rates("4", "20");
        } else if (m.contains("sonnet-5-5")) {
            return rates("2", "10");
        } else if (m.contains("haiku-5-5")) {
            return rates("0.10", "0.50");
        } else if (m.contains("opus")) {
            return rates("15", "75");
        } else if (m.contains("haiku")) {
            return rates("0.25", "1.25");
        } else if (m.contains("sonnet") || m.contains("claude")) {
            return rates("3", "15");
        } else if (m.contains("gpt-4o-mini")) {
            return rates("0.15", "0.6");
        } else if (m.contains("gpt-4")) {
            return rates("5", "15");
        } else if (m.contains("llama") || m.contains("mistral") || m.contains("ollama")) {
            return rates("0", "0");
        }
        return rates("3", "15");
    }

    /**
     * Rates for a model: the best matching {@code AIG_ModelPricing} row, else {@link #defaultRates(String)}.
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
        return defaultRates(modelName);
    }

    private static MAIModelPricing bestMatch(Properties ctx, int providerId, String modelName, String trxName) {
        List<MAIModelPricing> rows = new Query(ctx, I_AIG_ModelPricing.Table_Name,
                "IsActive='Y' AND AD_Client_ID IN (0,?) AND (ValidFrom IS NULL OR ValidFrom<=?)"
                + " AND (COALESCE(AIG_Provider_ID,0)=0 OR AIG_Provider_ID=?)", trxName)
            .setParameters(Env.getAD_Client_ID(ctx), new Timestamp(System.currentTimeMillis()), providerId)
            .list();
        String model = modelName.toLowerCase(Locale.ROOT);
        MAIModelPricing best = null;
        for (MAIModelPricing row : rows) {
            String name = row.getModelName() == null ? "" : row.getModelName().toLowerCase(Locale.ROOT);
            if (name.isEmpty() || !model.startsWith(name)) {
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

    private static Rates rates(String in, String out) {
        return new Rates(new BigDecimal(in), new BigDecimal(out), "built-in");
    }

    /** Microdollars to whole cents, rounded up; budgets count in cents. */
    public static int centsFromMicrodollars(long microdollars) {
        if (microdollars <= 0) {
            return 0;
        }
        return (int) ((microdollars + 9_999) / 10_000);
    }
}
