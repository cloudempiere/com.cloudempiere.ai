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
import org.compiere.model.MTable;
import org.compiere.util.CLogger;
import org.zkoss.zk.ui.event.Events;
import org.zkoss.zul.Button;
import org.zkoss.zul.Div;
import org.zkoss.zul.Label;

import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposal;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposals;

/**
 * A change the AI prepared, shown under its answer with an Apply button (AI ADR-064 decision 2, CLD-3167). The AI only
 * validated it; the person's click applies it for the person. After a save the card shows what was saved and a link to
 * open it; after a refusal it shows why, and Apply stays available.
 */
public class AIProposalCard extends Div {

    private static final long serialVersionUID = 1L;
    private static final CLogger log = CLogger.getCLogger(AIProposalCard.class);

    private final transient ToolProposal proposal;
    private final Properties ctx;
    private final Button applyButton = new Button("Apply");
    private final Div outcome = new Div();

    /**
     * @param ctx   the person's context, the one the chat runs with
     * @param offer the proposal and whether it may be applied from the chat
     */
    public AIProposalCard(Properties ctx, ToolProposals.Offer offer) {
        this.ctx = ctx;
        this.proposal = offer.proposal();
        setSclass("ai-proposal-card");
        setStyle("border: 1px solid #D0D5DD; border-radius: 8px; padding: 10px 12px; margin-top: 8px; "
                + "background: #F9FAFB; display: flex; flex-direction: column; gap: 4px; font-size: 12px;");

        Label title = new Label(proposal.title());
        title.setStyle("font-weight: 600;");
        appendChild(title);
        for (String line : proposal.lines()) {
            appendChild(new Label(line));
        }
        Label note = new Label("Nothing is saved until you press Apply.");
        note.setStyle("color: #667085;");
        appendChild(note);

        if (offer.applicable()) {
            applyButton.setSclass("btn-primary");
            applyButton.setStyle("width: fit-content; margin-top: 4px;");
            applyButton.addEventListener(Events.ON_CLICK, e -> apply());
            appendChild(applyButton);
        } else {
            Label reason = new Label(offer.reason());
            reason.setStyle("color: #B42318;");
            appendChild(reason);
        }
        appendChild(outcome);
    }

    private void apply() {
        applyButton.setDisabled(true);
        ToolProposal.Outcome result;
        try {
            result = proposal.apply(ctx);
        } catch (RuntimeException e) {
            log.log(Level.WARNING, "Apply of '" + proposal.title() + "' failed: " + e, e);
            result = new ToolProposal.Outcome(false, "The change could not be saved.", null, 0);
        }
        showOutcome(result);
    }

    private void showOutcome(ToolProposal.Outcome result) {
        outcome.getChildren().clear();
        Label message = new Label(result.message());
        message.setStyle(result.ok() ? "color: #067647; font-weight: 600;" : "color: #B42318;");
        outcome.appendChild(message);
        if (!result.ok()) {
            // a refusal leaves the plan as it was: the person may fix the cause and try again
            applyButton.setDisabled(false);
            return;
        }
        applyButton.setVisible(false);
        if (result.tableName() != null && result.recordId() > 0) {
            int tableId = MTable.getTable_ID(result.tableName());
            if (tableId > 0) {
                Button open = new Button("Open");
                open.setStyle("width: fit-content; margin-top: 4px;");
                open.addEventListener(Events.ON_CLICK, e -> AEnv.zoom(tableId, result.recordId()));
                outcome.appendChild(open);
            }
        }
    }
}
