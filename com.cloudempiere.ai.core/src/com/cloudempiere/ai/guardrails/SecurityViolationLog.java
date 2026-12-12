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
package com.cloudempiere.ai.guardrails;

import java.util.Properties;
import java.util.logging.Level;

import org.compiere.util.CLogger;
import org.compiere.util.Env;

import com.cloudempiere.ai.guardrails.dto.GuardResult;
import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.model.X_AIG_SecurityViolation;

/**
 * Writes {@code AIG_SecurityViolation}: every refusal of the AI, in one place for the security admin (ADR-048,
 * CLD-2546). Guardrail refusals store the violation type and reason, not the refused text, which may be the personal
 * data the guard caught. A refused query links its {@code AIG_QueryAudit} row, which holds the SQL.
 *
 * <p>{@code AD_User_ID} is the provider's AI user, who executes (ADR-007); {@code CreatedBy} and {@code AD_Role_ID}
 * are the login user's, whose rights the AI inherits.
 */
public final class SecurityViolationLog {

    private static final CLogger log = CLogger.getCLogger(SecurityViolationLog.class);

    /** Source: the user's message was refused */
    public static final String INPUT = X_AIG_SecurityViolation.AIGVIOLATIONSOURCE_InputGuardrail;
    /** Source: the model's answer was refused */
    public static final String OUTPUT = X_AIG_SecurityViolation.AIGVIOLATIONSOURCE_OutputGuardrail;
    /** Source: a query was refused */
    public static final String QUERY = X_AIG_SecurityViolation.AIGVIOLATIONSOURCE_QueryAccess;

    /** Violation type of a refused query */
    public static final String QUERY_DENIED = "QUERY_DENIED";

    private SecurityViolationLog() {
    }

    /**
     * Records a guardrail refusal; does nothing when {@code result} is not a refusal.
     *
     * @param ctx        context of the login user
     * @param providerId AIG_Provider_ID
     * @param source     {@link #INPUT} or {@link #OUTPUT}
     * @param result     the guard's result
     */
    public static void guardrail(Properties ctx, int providerId, String source, GuardResult result) {
        if (result == null || !result.isBlocked()) {
            return;
        }
        String reason = result.getBlockReason();
        if (result.getViolations() != null && !result.getViolations().isEmpty()) {
            reason += " " + result.getViolations();
        }
        record(ctx, providerId, source, result.getViolationType(), reason, 0);
    }

    /**
     * Writes one row; never throws, so the refusal reaches the user whatever happens here.
     *
     * @param ctx          context of the login user
     * @param providerId   AIG_Provider_ID
     * @param source       {@link #INPUT}, {@link #OUTPUT} or {@link #QUERY}
     * @param type         violation type, e.g. PROMPT_INJECTION or {@link #QUERY_DENIED}
     * @param reason       why it was refused
     * @param queryAuditId the refused query's AIG_QueryAudit_ID, or 0
     */
    public static void record(Properties ctx, int providerId, String source, String type, String reason,
            int queryAuditId) {
        if (ctx == null || providerId <= 0) {
            log.warning("Security violation not recorded (no context or provider): " + source + " " + type);
            return;
        }
        try {
            X_AIG_SecurityViolation row = new X_AIG_SecurityViolation(ctx, 0, null);
            MAIProvider provider = new MAIProvider(ctx, providerId, null);
            row.setAIG_Provider_ID(providerId);
            row.setAD_User_ID(provider.getAD_User_ID() > 0 ? provider.getAD_User_ID() : Env.getAD_User_ID(ctx));
            row.setAD_Role_ID(Env.getAD_Role_ID(ctx));
            row.setAIGViolationSource(source);
            row.setAIGViolationType(truncate(type != null ? type : "UNKNOWN", 60));
            row.setAIGPermissionDeniedReason(truncate(reason, 1000));
            row.setAIG_QueryAudit_ID(queryAuditId);
            row.saveEx();
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to record the security violation", e);
        }
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
