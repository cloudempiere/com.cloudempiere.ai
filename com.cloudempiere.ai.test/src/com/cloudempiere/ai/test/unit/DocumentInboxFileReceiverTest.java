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
package com.cloudempiere.ai.test.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

import org.adempiere.exceptions.AdempiereException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.chat.IChatFileReceiver.Receipt;
import com.cloudempiere.ai.chat.IChatFileReceiver.Result;
import com.cloudempiere.ai.test.categories.UnitTest;
import com.cloudempiere.ai.test.unit.CommandToolsTest.Dispatch;
import com.cloudempiere.ai.test.unit.CommandToolsTest.Dispatcher;
import com.cloudempiere.ai.test.unit.CommandToolsTest.FakeCommand;
import com.cloudempiere.ai.test.unit.CommandToolsTest.Registry;
import com.cloudempiere.command.CommandContext;
import com.cloudempiere.command.CommandResult;
import com.cloudempiere.command.Mode;
import com.cloudempiere.command.UserError;
import com.cloudempiere.command.ai.DocumentInboxFileReceiver;
import com.cloudempiere.dms.api.inbox.IDocumentInbox;
import com.cloudempiere.dms.api.inbox.IDocumentInbox.Progress;
import com.cloudempiere.dms.api.inbox.IDocumentInbox.Step;

/** Files given to the chat go to the document inbox (CLD-3178), without a database: the inbox and the dispatcher are replaced. */
@UnitTest
public class DocumentInboxFileReceiverTest {

    private static final byte[] FILE = "\uFEFF <Invoice/>".getBytes(StandardCharsets.UTF_8);

    private final Inbox inbox = new Inbox();
    private final Dispatcher dispatcher = new Dispatcher();
    private final Properties ctx = new Properties();
    private final DocumentInboxFileReceiver receiver = new DocumentInboxFileReceiver() {
        @Override
        protected int organization(Properties ctx) {
            return 11;
        }

        @Override
        protected String tableName(Properties ctx, int AD_Table_ID) {
            return "table" + AD_Table_ID;
        }

        @Override
        protected String text(Properties ctx, String message, Object... values) {
            return message + Arrays.toString(values);
        }
    };

    @BeforeEach
    void wire() {
        receiver.setInbox(inbox);
        receiver.setDispatcher(dispatcher);
        receiver.setRegistry(new Registry(new FakeCommand("invoice.importVendor", List.of("C_Invoice"))));
    }

    @Test
    void theFileGoesToTheOrganizationOfTheLoginAndIsAskedForLater() {
        inbox.receipt = new IDocumentInbox.Receipt(true, 77, 0, 0, "stored");

        assertThat(receiver.receive(ctx, "a.xml", FILE)).isEqualTo(new Receipt("stored", null, 0, "77"));
        assertThat(inbox.added).isEqualTo("a.xml/14/11");
    }

    @Test
    void aFileThatIsAnInvoiceAlreadyOpensThatInvoice() {
        inbox.receipt = new IDocumentInbox.Receipt(false, 77, 318, 1000042, "received before");

        assertThat(receiver.receive(ctx, "a.xml", FILE)).isEqualTo(new Receipt("received before", "table318", 1000042, null));
    }

    @Test
    void aFileReceivedBeforeThatStillWaitsIsAskedForAgain() {
        inbox.receipt = new IDocumentInbox.Receipt(false, 77, 0, 0, "received before");

        assertThat(receiver.receive(ctx, "a.xml", FILE).pending()).isEqualTo("77");
    }

    @Test
    void aPhotoIsNotAskedForAsNothingReadsItYet() {
        inbox.receipt = new IDocumentInbox.Receipt(true, 77, 0, 0, "stored, not read automatically yet");

        assertThat(receiver.receive(ctx, "a.pdf", "%PDF-1.4".getBytes(StandardCharsets.UTF_8)).pending()).as("its text is read").isEqualTo("77");
        assertThat(receiver.receive(ctx, "a.jpg", new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J' }).pending()).isNull();
        assertThat(receiver.receive(ctx, "a.xml", "<Invoice/>".getBytes(StandardCharsets.UTF_16)).pending()).isEqualTo("77");
    }

    @Test
    void aFileTheRoleMayNotSeeIsNotAskedFor() {
        inbox.receipt = new IDocumentInbox.Receipt(false, 0, 0, 0, "received before");

        assertThat(receiver.receive(ctx, "a.xml", FILE).pending()).isNull();
    }

    @Test
    void aRefusalReachesTheChat() {
        assertThatThrownBy(() -> receiver.receive(ctx, "a.docx", FILE)).isInstanceOf(AdempiereException.class);
    }

    @Test
    void nothingIsSaidWhileTheFileIsNotRead() {
        inbox.progress = new Progress(Step.WAITING, null, null);

        assertThat(receiver.result(ctx, "77")).isEmpty();
        assertThat(dispatcher.calls).isEmpty();
    }

    @Test
    void aReadInvoiceIsValidatedForThePersonAndBecomesTheCard() {
        inbox.progress = new Progress(Step.INVOICE, "FV-1", null);
        dispatcher.result = CommandResult.ok("{\"summary\":\"Invoice FV-1\",\"messageId\":77,\"amount\":12}");

        Result result = receiver.result(ctx, "77").orElseThrow();

        assertThat(dispatcher.calls).as("a dry run, of this very message").containsExactly(
                new Dispatch("invoice.importVendor", Mode.VALIDATE, CommandContext.CHANNEL_CHAT, "{\"messageId\":77}", ctx, 0));
        assertThat(result.text()).isEqualTo("AI_FileInvoiceReady[FV-1]");
        assertThat(result.proposal().lines()).containsExactly("Summary: Invoice FV-1", "Amount: 12");
    }

    @Test
    void anInvoiceThatCannotBecomeADraftSaysWhyAndHasNoCard() {
        inbox.progress = new Progress(Step.INVOICE, "FV-1", null);
        dispatcher.result = CommandResult.error(UserError.of(UserError.INVALID, "No supplier"));

        Result result = receiver.result(ctx, "77").orElseThrow();

        assertThat(result.text()).isEqualTo("AI_FileInvoiceToCheck[FV-1, \n- No supplier]");
        assertThat(result.proposal()).isNull();
    }

    @Test
    void aFileThatCouldNotBeReadSaysWhatToDo() {
        inbox.progress = new Progress(Step.NOT_READ, null, "enter it by hand");

        assertThat(receiver.result(ctx, "77")).isEqualTo(Optional.of(new Result("enter it by hand", null)));
    }

    @Test
    void aClosedFileEndsTheWaitWithoutAWord() {
        inbox.progress = new Progress(Step.CLOSED, null, null);

        assertThat(receiver.result(ctx, "77")).isEqualTo(Optional.of(new Result(null, null)));
    }

    private static final class Inbox implements IDocumentInbox {
        private Receipt receipt;
        private Progress progress;
        private String added;

        @Override
        public boolean isOn(Properties ctx) {
            return true;
        }

        @Override
        public Receipt add(Properties ctx, String fileName, byte[] content, int AD_Org_ID) {
            if (receipt == null)
                throw new AdempiereException("wrong type");
            added = fileName + "/" + content.length + "/" + AD_Org_ID;
            return receipt;
        }

        @Override
        public Receipt addStored(Properties ctx, String vaultId, int AD_Org_ID, String trxName) {
            throw new AssertionError("the chat has the content");
        }

        @Override
        public Progress progress(Properties ctx, int AD_Queue_Message_ID) {
            assertThat(AD_Queue_Message_ID).isEqualTo(77);
            return progress;
        }
    }
}
