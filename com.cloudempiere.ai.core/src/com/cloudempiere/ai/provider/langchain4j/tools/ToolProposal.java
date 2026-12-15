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

import java.math.BigDecimal;
import java.util.List;
import java.util.Properties;

/**
 * A change a tool prepared and a person may apply (AI ADR-064 decision 2, CLD-3167): the AI validates, the chat shows
 * the plan with an Apply button, and the person's click calls {@link #apply}. {@code ExecutionGuard} decides from
 * {@link #action}, {@link #tables}, {@link #affectedRecords} and {@link #amount} whether the button is offered.
 */
public interface ToolProposal {

    /**
     * What applying did.
     *
     * @param ok         whether the change is saved
     * @param message    why it is not saved, in the person's language (e.g. the dispatcher's refusal); null for the
     *                   chat's own text
     * @param tableName  the table of the saved record, to open it; null when there is none
     * @param recordId   the saved record; 0 when there is none
     * @param documentNo the saved record's document number, to show; null when there is none
     */
    record Outcome(boolean ok, String message, String tableName, int recordId, String documentNo) {
    }

    /** A short title, e.g. "New request". */
    String title();

    /** The plan as lines for a person, e.g. "Customer: Joe Block". */
    List<String> lines();

    /** The kind of change for {@code ExecutionGuard}, e.g. {@code CREATE} or {@code UPDATE}. */
    String action();

    /** The tables the change writes, for {@code ExecutionGuard}; the strictest decision of all of them counts. */
    List<String> tables();

    /** How many records the change writes. */
    default int affectedRecords() {
        return 1;
    }

    /** The amount involved, for {@code ExecutionGuard}; null when none. */
    default BigDecimal amount() {
        return null;
    }

    /**
     * Applies the change for the person whose context this is. Called on the person's click only, never by the AI.
     *
     * @param ctx the person's context
     */
    Outcome apply(Properties ctx);
}
