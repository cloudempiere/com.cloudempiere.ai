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
package com.cloudempiere.ai.component;

import java.util.Properties;
import java.util.logging.Level;

import org.adempiere.webui.apps.AEnv;
import org.adempiere.webui.component.Button;
import org.adempiere.webui.component.Label;
import org.compiere.model.MTable;
import org.compiere.util.CLogger;
import org.compiere.util.Msg;
import org.zkoss.zk.ui.event.Events;
import org.zkoss.zul.Div;

import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposal;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposals;

/**
 * A change the AI prepared, shown under its answer with an Apply button (AI ADR-064 decision 2, CLD-3167). The AI only
 * validated it; the person's click applies it for the person. After a save the card shows what was saved and a link to
 * open it; after a refusal it shows why, and Apply stays available.
 *
 * <p>Blocks: a card (title, plan lines, note, action button, outcome); styled by the {@code clde-ai-proposal-*} classes
 * the chat injects ({@link AIChatStreamingMessage}).
 */
public class AIProposalCard extends Div {

    private static final long serialVersionUID = 1L;
    private static final CLogger log = CLogger.getCLogger(AIProposalCard.class);

    private final transient ToolProposal proposal;
    private final Properties ctx;
    private final Button applyButton = new Button();
    private final Div outcome = new Div();
    private final Label note = new Label();

    /**
     * @param ctx   the person's context, the one the chat runs with
     * @param offer the proposal and whether it may be applied from the chat
     */
    public AIProposalCard(Properties ctx, ToolProposals.Offer offer) {
        this.ctx = ctx;
        this.proposal = offer.proposal();
        setSclass("clde-ai-proposal");

        Label title = new Label(proposal.title());
        title.setSclass("clde-ai-proposal-title");
        appendChild(title);
        for (String line : proposal.lines()) {
            // not the label of the web client: it takes every "&" for a shortcut mark and drops it ("C&W")
            appendChild(new org.zkoss.zul.Label(line));
        }
        note.setValue(Msg.getMsg(ctx, "AI_ProposalNothingSaved"));
        note.setSclass("clde-ai-proposal-note");
        appendChild(note);

        if (offer.applicable()) {
            applyButton.setLabel(Msg.getMsg(ctx, "AI_ProposalApply"));
            applyButton.setSclass("btn-primary clde-ai-proposal-action");
            applyButton.addEventListener(Events.ON_CLICK, e -> apply());
            appendChild(applyButton);
        } else {
            Label reason = new Label(Msg.getMsg(ctx, offer.reason()));
            reason.setSclass("clde-ai-proposal-error");
            appendChild(reason);
        }
        appendChild(outcome);
    }

    private void apply() {
        applyButton.setDisabled(true);
        ToolProposal.Outcome result;
        try {
            result = proposal.apply(ctx);
        } catch (RuntimeException | LinkageError e) {
            // LinkageError: a bundle of the proposal is older than this chat (e.g. a command lib without preparedBy)
            log.log(Level.WARNING, "Apply of '" + proposal.title() + "' failed: " + e, e);
            result = new ToolProposal.Outcome(false, null, null, 0, null);
        }
        showOutcome(result);
    }

    private void showOutcome(ToolProposal.Outcome result) {
        outcome.getChildren().clear();
        String text;
        if (!result.ok())
            text = result.message() == null || result.message().isBlank() ? Msg.getMsg(ctx, "AI_ProposalNotSaved")
                    : result.message();
        else
            text = Msg.getMsg(ctx, "AI_ProposalSaved", new Object[] { result.documentNo() == null
                    || result.documentNo().isBlank() ? String.valueOf(result.recordId()) : result.documentNo() });
        org.zkoss.zul.Label message = new org.zkoss.zul.Label(text); // keeps "&", as the lines above
        message.setSclass(result.ok() ? "clde-ai-proposal-saved" : "clde-ai-proposal-error");
        outcome.appendChild(message);
        if (!result.ok()) {
            // a refusal leaves the plan as it was: the person may fix the cause and try again
            applyButton.setDisabled(false);
            return;
        }
        applyButton.setVisible(false);
        note.setVisible(false); // "nothing is saved until you press Apply" is over
        if (result.tableName() != null && result.recordId() > 0) {
            int tableId = MTable.getTable_ID(result.tableName());
            if (tableId > 0) {
                Button open = new Button(Msg.getMsg(ctx, "AI_ProposalOpen"));
                open.setSclass("clde-ai-proposal-action");
                open.addEventListener(Events.ON_CLICK, e -> AEnv.zoom(tableId, result.recordId()));
                outcome.appendChild(open);
            }
        }
    }
}
