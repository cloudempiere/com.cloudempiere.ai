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
package com.cloudempiere.ai.process;

import java.util.Map;

import org.adempiere.base.Service;
import org.adempiere.base.annotation.Process;
import org.adempiere.util.IProcessUI;
import org.compiere.process.ProcessInfoParameter;
import org.compiere.process.SvrProcess;
import org.compiere.util.AdempiereUserError;

import com.cloudempiere.ai.rag.IRagService;
import com.cloudempiere.ai.rag.ingest.IngestResult;

/**
 * RAG Ingestion (maintenance): embeds AD metadata, knowledge entries and the sources of any other
 * {@code IKnowledgeIngestor} plugin into {@code AIG_Embedding} for the logged-in tenant (CLD-3136, ADR-040).
 *
 * <p>Saved knowledge entries are embedded by events; this bulk run covers what events never see: the first fill
 * after a deploy, AD changes made by SQL migrations or 2Pack, and a full rebuild after a change of embedding model.
 * Run it from the menu or from an {@code AD_Scheduler} entry (for example nightly): as System for the shared
 * dictionary, which every tenant searches, and in each tenant for its knowledge entries and own dictionary objects.
 *
 * <p>Parameters: {@code SourceType} (free text; blank = every registered source type) and {@code IsForceRefresh}
 * (embed again even when the source looks up to date).
 */
@Process
public class RagIngest extends SvrProcess {

    private String p_SourceType;
    private boolean p_IsForceRefresh;

    @Override
    protected void prepare() {
        for (ProcessInfoParameter para : getParameter()) {
            String name = para.getParameterName();
            if ("SourceType".equals(name)) {
                p_SourceType = para.getParameterAsString();
            } else if ("IsForceRefresh".equals(name)) {
                p_IsForceRefresh = para.getParameterAsBoolean();
            }
        }
    }

    @Override
    protected String doIt() throws Exception {
        IRagService rag = Service.locator().locate(IRagService.class).getService();
        if (rag == null) {
            throw new AdempiereUserError("RAG service not available (AI plugin not started)");
        }
        if (!rag.isAvailable()) {
            throw new AdempiereUserError("RAG is off: " + rag.getUnavailableReason());
        }
        IProcessUI ui = processUI;
        if (ui != null) {
            ui.statusUpdate("Embedding " + (p_SourceType == null ? "all sources" : p_SourceType) + "...");
        }

        if (p_SourceType != null && !p_SourceType.isBlank()) {
            IngestResult result = rag.ingestSource(getCtx(), p_SourceType.trim(), p_IsForceRefresh);
            if (result == null) {
                throw new AdempiereUserError("No ingestor for source type '" + p_SourceType + "'. Registered: "
                    + rag.getSourceTypes());
            }
            addLog(p_SourceType + ": " + result);
            failIfAnyFailed(Map.of(p_SourceType, result));
            return p_SourceType + ": " + result.getDocumentsAdded() + " added";
        }

        Map<String, IngestResult> results = rag.ingestAll(getCtx(), p_IsForceRefresh);
        int added = 0;
        for (Map.Entry<String, IngestResult> e : results.entrySet()) {
            addLog(e.getKey() + ": " + e.getValue());
            added += e.getValue().getDocumentsAdded();
        }
        failIfAnyFailed(results);
        return results.size() + " source types, " + added + " added"
            + (results.size() < rag.getSourceTypes().size() ? " (the others were up to date)" : "");
    }

    /** A source that failed, or embedded with errors, fails the run: the scheduler and the user must see it. */
    private void failIfAnyFailed(Map<String, IngestResult> results) {
        StringBuilder failed = new StringBuilder();
        for (Map.Entry<String, IngestResult> e : results.entrySet()) {
            IngestResult r = e.getValue();
            if (!r.isSuccess() || !r.getErrors().isEmpty()) {
                String why = r.getErrorMessage() != null ? r.getErrorMessage()
                    : r.getErrors().isEmpty() ? "failed" : r.getErrors().size() + " errors, first: " + r.getErrors().get(0);
                failed.append(failed.length() == 0 ? "" : "; ").append(e.getKey()).append(": ").append(why);
            }
        }
        if (failed.length() > 0) {
            throw new AdempiereUserError("RAG ingestion failed - " + failed);
        }
    }
}