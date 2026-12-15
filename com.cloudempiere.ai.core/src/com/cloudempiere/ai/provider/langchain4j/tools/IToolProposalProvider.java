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

import java.util.Optional;
import java.util.Properties;

/**
 * Turns a finished tool call into a {@link ToolProposal} a person may apply (AI ADR-064 decision 2, CLD-3167). An OSGi
 * service: the chat asks every provider after each tool call. Bundles that add tools register one for their tools,
 * e.g. the platform-command bridge for command tools; core knows nothing about commands.
 */
public interface IToolProposalProvider {

    /**
     * @param ctx       the person's context
     * @param call      the channel and the AI user of the call; the AI user is recorded as having prepared the change
     * @param toolName  the tool the model called
     * @param arguments the arguments it called it with (JSON)
     * @param result    what the tool returned
     * @return the proposal; empty when the call prepared nothing to apply (another tool, a failed validation)
     */
    Optional<ToolProposal> propose(Properties ctx, RuntimeToolContext call, String toolName, String arguments,
            String result);
}
