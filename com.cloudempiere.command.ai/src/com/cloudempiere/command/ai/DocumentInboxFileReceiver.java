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
package com.cloudempiere.command.ai;

import java.util.Optional;
import java.util.Properties;
import java.util.stream.Collectors;

import org.compiere.model.MTable;
import org.compiere.util.Env;
import org.compiere.util.Msg;
import org.json.JSONObject;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import com.cloudempiere.ai.chat.IChatFileReceiver;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposal;
import com.cloudempiere.command.CommandContext;
import com.cloudempiere.command.CommandResult;
import com.cloudempiere.command.ICommandDispatcher;
import com.cloudempiere.command.ICommandRegistry;
import com.cloudempiere.command.Mode;
import com.cloudempiere.command.UserError;
import com.cloudempiere.dms.api.inbox.IDocumentInbox;
import com.cloudempiere.dms.api.inbox.IDocumentInbox.Progress;

/**
 * Files given to the chat go to the document inbox (ADR-023, CLD-3178). Once the inbox has read an e-invoice, the command
 * {@code invoice.importVendor} is validated for the person, and its plan becomes the same card as after a question to the AI.
 *
 * <p>The package of the inbox is an optional import: on a core without it this component does not start and the chat takes no
 * files.
 */
@Component(service = IChatFileReceiver.class, immediate = true)
public class DocumentInboxFileReceiver implements IChatFileReceiver {

    static final String COMMAND = "invoice.importVendor";
    /** The invoice {0} is read and can become a draft. */
    static final String MSG_READY = "AI_FileInvoiceReady";
    /** The invoice {0} is read, but something is missing: {1}. */
    static final String MSG_TO_CHECK = "AI_FileInvoiceToCheck";
    private static final int MAX_ERRORS = 5;

    private IDocumentInbox inbox;
    private ICommandRegistry registry;
    private ICommandDispatcher dispatcher;

    @Reference
    public void setInbox(IDocumentInbox inbox) {
        this.inbox = inbox;
    }

    @Reference
    public void setRegistry(ICommandRegistry registry) {
        this.registry = registry;
    }

    @Reference
    public void setDispatcher(ICommandDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Override
    public boolean isOn(Properties ctx) {
        return inbox.isOn(ctx);
    }

    /** The document belongs to the organization the person is logged into; with "*" the inbox takes its default. */
    @Override
    public Receipt receive(Properties ctx, String fileName, byte[] content) {
        IDocumentInbox.Receipt receipt = inbox.add(ctx, fileName, content, organization(ctx));
        boolean hasRecord = receipt.AD_Table_ID() > 0 && receipt.Record_ID() > 0;
        // also for a file received before: it may still wait, and the person gets its card again
        // not for a photo: nothing reads it yet (CLD-3179), and the receipt has said so
        String pending = hasRecord || receipt.AD_Queue_Message_ID() <= 0 || !isXml(content) && !isPdf(content) ? null : String.valueOf(receipt.AD_Queue_Message_ID());
        return new Receipt(receipt.text(), hasRecord ? tableName(ctx, receipt.AD_Table_ID()) : null, receipt.Record_ID(), pending);
    }

    private static boolean isPdf(byte[] content) {
        return content.length > 4 && content[0] == '%' && content[1] == 'P' && content[2] == 'D' && content[3] == 'F';
    }

    /** Whether the first character is the one XML starts with, after a byte order mark and spaces. */
    private static boolean isXml(byte[] content) {
        for (byte b : content)
            if (b > ' ')
                return b == '<';
        return false;
    }

    /** A seam for tests, which have no database. */
    protected int organization(Properties ctx) {
        return Env.getAD_Org_ID(ctx);
    }

    /** A seam for tests, which have no database. */
    protected String tableName(Properties ctx, int AD_Table_ID) {
        return MTable.getTableName(ctx, AD_Table_ID);
    }

    /** A seam for tests, which have no database. */
    protected String text(Properties ctx, String message, Object... values) {
        return Msg.getMsg(ctx, message, values);
    }

    @Override
    public Optional<Result> result(Properties ctx, String pending) {
        int messageId = Integer.parseInt(pending);
        Progress progress = inbox.progress(ctx, messageId);
        switch (progress.step()) {
        case WAITING:
            return Optional.empty();
        case NOT_READ:
            return Optional.of(new Result(progress.text(), null));
        case INVOICE:
            return Optional.of(invoice(ctx, messageId, progress.invoiceNo()));
        default:
            return Optional.of(new Result(null, null));
        }
    }

    private Result invoice(Properties ctx, int messageId, String invoiceNo) {
        // the message and not the number: two suppliers may use the same one
        String draft = new JSONObject().put("messageId", messageId).toString();
        // no AI actor and nobody who prepared it: the person gave the file, no model took part
        CommandResult result = CallerContext.call(ctx, () -> dispatcher.dispatch(COMMAND, Mode.VALIDATE, CommandContext.CHANNEL_CHAT, draft, ctx,
                CommandProposalProvider.NO_ACTOR));
        if (!result.isOk())
            return new Result(text(ctx, MSG_TO_CHECK, invoiceNo,
                    result.userErrors().stream().limit(MAX_ERRORS).map(UserError::message).map(m -> "\n- " + m).collect(Collectors.joining())), null);
        ToolProposal proposal = new CommandProposalProvider(registry, dispatcher)
                .propose(ctx, null, CommandToolProvider.toolName(COMMAND), draft, CommandResults.toToolResult(result)).orElse(null);
        return new Result(text(ctx, MSG_READY, invoiceNo), proposal);
    }
}
