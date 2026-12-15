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
package com.cloudempiere.ai.provider.langchain4j.tools;

import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.logging.Level;

import org.adempiere.base.Service;
import org.compiere.util.CLogger;

import com.cloudempiere.ai.guardrails.ExecutionGuard;
import com.cloudempiere.ai.guardrails.ExecutionGuard.ApprovalDecision;
import com.cloudempiere.ai.guardrails.ExecutionGuard.RiskAssessment;

/**
 * Finds the proposal of a finished tool call and decides with {@link ExecutionGuard} whether the person may apply it
 * from the chat (AI ADR-064 decision 2, CLD-3167). Until a policy allows more, every change needs the person's click,
 * whatever the guard returns; {@code BLOCK} and {@code REQUIRE_HUMAN_APPROVAL} offer no button, because the chat has
 * no supervisor approval yet.
 */
public final class ToolProposals {

    private static final CLogger log = CLogger.getCLogger(ToolProposals.class);

    /** AD_Message: the guard refuses the change */
    public static final String MSG_NOT_ALLOWED = "AI_ProposalNotAllowed";
    /** AD_Message: the change needs a supervisor, which the chat does not offer */
    public static final String MSG_NEEDS_SUPERVISOR = "AI_ProposalNeedsSupervisor";

    /**
     * A proposal as the chat offers it.
     *
     * @param proposal   the proposal
     * @param applicable whether the Apply button is offered
     * @param reason     why not, as an AD_Message key, when it is not; null otherwise
     */
    public record Offer(ToolProposal proposal, boolean applicable, String reason) {
    }

    private ToolProposals() {
    }

    /** The offer for a finished tool call, from the registered {@link IToolProposalProvider} services. */
    public static Optional<Offer> find(Properties ctx, RuntimeToolContext call, String toolName, String arguments,
            String result) {
        List<IToolProposalProvider> providers = Service.locator().list(IToolProposalProvider.class).getServices();
        return find(providers, new ExecutionGuard(), ctx, call, toolName, arguments, result);
    }

    /** As {@link #find(Properties, RuntimeToolContext, String, String, String)}, with the providers and the guard given. */
    public static Optional<Offer> find(List<? extends IToolProposalProvider> providers, ExecutionGuard guard,
            Properties ctx, RuntimeToolContext call, String toolName, String arguments, String result) {
        if (providers == null)
            return Optional.empty();
        for (IToolProposalProvider provider : providers) {
            try {
                Optional<ToolProposal> proposal = provider.propose(ctx, call, toolName, arguments, result);
                if (proposal != null && proposal.isPresent())
                    return Optional.of(offer(guard, proposal.get()));
            } catch (RuntimeException e) {
                // one provider that fails must not take the answer down; the change is simply not offered
                log.log(Level.WARNING, "Proposal of tool " + toolName + " failed: " + e, e);
            }
        }
        return Optional.empty();
    }

    /**
     * Keeps the latest call of each tool: a tool called again replaces its earlier proposal, and a call that prepared
     * nothing (its draft failed validation) removes it, so an answer offers Apply only for the draft the model ended
     * with, once per tool.
     *
     * @param proposals the proposals of one answer by tool name, in call order
     * @param toolName  the tool that finished
     * @param offer     what the call offers, from {@link #find}
     */
    public static void collect(java.util.Map<String, Offer> proposals, String toolName, Optional<Offer> offer) {
        proposals.remove(toolName);
        offer.ifPresent(o -> proposals.put(toolName, o));
    }

    /** Whether the guard lets the person apply the proposal from the chat. */
    public static Offer offer(ExecutionGuard guard, ToolProposal proposal) {
        List<String> tables = proposal.tables() == null || proposal.tables().isEmpty() ? List.of("")
                : proposal.tables();
        RiskAssessment risk = null;
        for (String table : tables) {
            RiskAssessment one = guard.assessRisk(proposal.action(), table, proposal.affectedRecords(),
                    proposal.amount());
            if (risk == null || one.getLevel().ordinal() > risk.getLevel().ordinal())
                risk = one;
        }
        if (risk.isBlocked()) {
            // the guard's reasons name actions and tables: for the log, not for the person
            log.warning("Apply of '" + proposal.title() + "' not offered: " + String.join(", ", risk.getReasons()));
            return new Offer(proposal, false, MSG_NOT_ALLOWED);
        }
        if (risk.getDecision() == ApprovalDecision.REQUIRE_HUMAN_APPROVAL)
            return new Offer(proposal, false, MSG_NEEDS_SUPERVISOR);
        return new Offer(proposal, true, null);
    }
}
