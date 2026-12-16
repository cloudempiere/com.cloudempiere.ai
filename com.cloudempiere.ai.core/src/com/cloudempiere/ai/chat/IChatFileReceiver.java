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
package com.cloudempiere.ai.chat;

import java.util.Optional;
import java.util.Properties;

import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposal;

/**
 * Takes the files a person gives to the chat (ADR-023, CLD-3178). An OSGi service of the capability that knows what to do with
 * them; without one, or with none switched on for the tenant, the chat takes no files. The model is not involved: the chat
 * says what the service answers.
 */
public interface IChatFileReceiver {

    /**
     * What became of a file.
     *
     * @param text      what the chat answers at once, in the person's language
     * @param tableName the table of the record made from the same file earlier, to open it; null when there is none
     * @param recordId  that record; 0 when there is none
     * @param pending   the key to ask {@link #result} with; null when nothing comes later
     */
    record Receipt(String text, String tableName, int recordId, String pending) {
    }

    /**
     * What the chat says when a file is done.
     *
     * @param text     the answer in the person's language; null when there is nothing left to say
     * @param proposal what the person may apply; null when there is nothing to apply
     */
    record Result(String text, ToolProposal proposal) {
    }

    /**
     * Whether the chat offers to take files: the tenant of the context has it switched on. It is no check of the role: what the role
     * may not see later ends {@link #result} without a word.
     */
    boolean isOn(Properties ctx);

    /**
     * Takes a file. Called on the request of the person, so it returns at once; reading it is for later.
     *
     * @throws org.adempiere.exceptions.AdempiereException with a text for the person when the file is not taken
     */
    Receipt receive(Properties ctx, String fileName, byte[] content);

    /**
     * Asks whether a file is done. Called again and again from a background thread, until it answers or the chat gives up.
     *
     * @param ctx     a copy of the person's context; the thread's own context is this one too
     * @param pending the key of the {@link Receipt}
     * @return empty while the file is not done
     */
    Optional<Result> result(Properties ctx, String pending);
}
