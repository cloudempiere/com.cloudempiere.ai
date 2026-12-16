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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.adempiere.base.Service;
import org.adempiere.exceptions.AdempiereException;
import org.adempiere.webui.AdempiereWebUI;
import org.adempiere.webui.component.Button;
import org.adempiere.webui.theme.ThemeManager;
import org.compiere.Adempiere;
import org.compiere.model.MTable;
import org.compiere.util.CLogger;
import org.compiere.util.Msg;
import org.zkoss.util.media.Media;
import org.zkoss.zk.ui.Desktop;
import org.zkoss.zk.ui.Executions;
import org.zkoss.zk.ui.Page;
import org.zkoss.zk.ui.event.Event;
import org.zkoss.zk.ui.event.Events;
import org.zkoss.zk.ui.event.UploadEvent;

import com.cloudempiere.ai.chat.IChatFileReceiver;
import com.cloudempiere.ai.chat.IChatFileReceiver.Receipt;
import com.cloudempiere.ai.chat.IChatFileReceiver.Result;
import com.cloudempiere.ai.guardrails.ExecutionGuard;
import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposals;
import com.cloudempiere.ai.util.AIMessageRenderer;
import com.cloudempiere.ai.util.AuthorisedUserContext;

/**
 * Gives files to the chat: the button beside the input, and the whole chat as the place to drop them, the way of the attachment
 * window of core (CLD-3178, ADR-023). The {@link IChatFileReceiver} stores a file and the chat answers at once, without the model.
 * A background check then asks until the file is read, and the chat shows what came out, with the Apply card when there is one.
 *
 * <p>Blocks: none (a button of the chat's input row).
 */
final class AIChatUpload extends Button {

    private static final long serialVersionUID = 1L;
    private static final CLogger log = CLogger.getCLogger(AIChatUpload.class);

    /** Tooltip of the button */
    static final String MSG_TOOLTIP = "AI_FileUpload";
    private static final int CHECK_SECONDS = 2;
    /** A queue that takes longer is busy or stopped: the chat has said already that the file waits in the inbox. */
    private static final int MAX_CHECKS = 60;

    private final AIChatWidget chat;
    private final Properties sessionCtx;
    private final transient IChatFileReceiver receiver;

    private AIChatUpload(AIChatWidget chat, Properties sessionCtx, IChatFileReceiver receiver) {
        this.chat = chat;
        this.sessionCtx = sessionCtx;
        this.receiver = receiver;
        setSclass("clde-ai-upload");
        setTooltiptext(Msg.getMsg(sessionCtx, MSG_TOOLTIP));
        if (ThemeManager.isUseFontIconForImage())
            setIconSclass("z-icon-Attachment");
        else
            setImage(ThemeManager.getThemeResource("images/Attachment24.png"));
        setUpload("multiple=true," + AdempiereWebUI.getUploadSetting());
        addEventListener(Events.ON_UPLOAD, e -> upload((UploadEvent) e));
    }

    /** The button, empty when nothing takes files for this person or the person has no access to the AI. */
    static Optional<AIChatUpload> create(AIChatWidget chat, Properties sessionCtx) {
        try {
            if (MAIProvider.getForUser(sessionCtx, null) == null)
                return Optional.empty();
            List<IChatFileReceiver> receivers = Service.locator().list(IChatFileReceiver.class).getServices();
            for (IChatFileReceiver receiver : receivers)
                if (receiver.isOn(sessionCtx))
                    return Optional.of(new AIChatUpload(chat, sessionCtx, receiver));
        } catch (RuntimeException | LinkageError e) {
            // the chat works without files too
            log.log(Level.WARNING, "The chat takes no files: " + e, e);
        }
        return Optional.empty();
    }

    /** The drop area of core's input.js needs the id the button has on the page, known only now. */
    @Override
    public void onPageAttached(Page newpage, Page oldpage) {
        super.onPageAttached(newpage, oldpage);
        chat.setWidgetOverride("_id_uploadButtonId", "'" + getUuid() + "'");
        chat.setWidgetOverride("_id_isFileDragDropArea", "true");
    }

    private void upload(UploadEvent event) {
        Media[] files = event.getMedias();
        if (files == null)
            return;
        for (Media file : files)
            if (file != null)
                upload(file);
    }

    private void upload(Media file) {
        int thread = chat.addFileEntry(file.getName());
        if (thread <= 0)
            return;
        Receipt receipt;
        try {
            receipt = receiver.receive(sessionCtx, file.getName(), bytes(file));
        } catch (AdempiereException e) {
            chat.addAnswer(AIMessageRenderer.escape(e.getLocalizedMessage()), thread, null); // a refusal, with a text for the person
            return;
        } catch (IOException | RuntimeException e) {
            log.log(Level.SEVERE, "A file given to the chat was not taken", e);
            chat.addAnswer(AIMessageRenderer.escape(Msg.getMsg(sessionCtx, "Error") + ": " + e.getLocalizedMessage()), thread, null);
            return;
        }
        chat.addAnswer(answer(receipt), thread, null);
        if (receipt.pending() != null)
            check(getDesktop(), AuthorisedUserContext.capture(), receipt.pending(), thread, 1);
    }

    private String answer(Receipt receipt) {
        String text = AIMessageRenderer.escape(receipt.text());
        if (receipt.tableName() == null || MTable.getTable_ID(receipt.tableName()) <= 0)
            return text;
        return text + "\n\n[[" + receipt.tableName() + ":" + receipt.recordId() + "|" + Msg.getMsg(sessionCtx, "AI_ProposalOpen") + "]]";
    }

    private static byte[] bytes(Media file) throws IOException {
        if (!file.isBinary())
            return file.getStringData().getBytes(StandardCharsets.UTF_8);
        if (file.inMemory())
            return file.getByteData();
        try (InputStream in = file.getStreamData()) {
            return in.readAllBytes();
        }
    }

    /** Asks later, on a thread of the pool with a copy of the person's context, and shows the result when the chat is still open. */
    private void check(Desktop desktop, Properties ctx, String pending, int thread, int times) {
        Adempiere.getThreadPoolExecutor().schedule(AuthorisedUserContext.runAs(ctx, () -> {
            if (!desktop.isAlive())
                return;
            try {
                Optional<Result> result = receiver.result(ctx, pending);
                if (result.isPresent())
                    show(desktop, result.get(), thread);
                else if (times < MAX_CHECKS)
                    check(desktop, ctx, pending, thread, times + 1);
            } catch (RuntimeException | LinkageError e) {
                // the file is safe in the inbox; only the news of it is missing here
                log.log(Level.WARNING, "No result for a file given to the chat: " + e, e);
            }
        }), CHECK_SECONDS, TimeUnit.SECONDS);
    }

    private void show(Desktop desktop, Result result, int thread) {
        if (result.text() == null)
            return;
        ToolProposals.Offer offer = result.proposal() == null ? null : ToolProposals.offer(new ExecutionGuard(), result.proposal());
        Executions.schedule(desktop, e -> {
            if (chat.getPage() != null)
                chat.addAnswer(AIMessageRenderer.escape(result.text()), thread, offer);
        }, new Event("onFileResult"));
    }
}
