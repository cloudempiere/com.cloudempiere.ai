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
package com.cloudempiere.ai.test.integration;


import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.compiere.model.MTable;
import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.idempiere.test.AbstractTestCase;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.provider.langchain4j.LangChain4jProviderFactory;
import com.cloudempiere.ai.settings.AIDatasets;
import com.cloudempiere.ai.test.categories.IntegrationTest;

import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;

/**
 * One real request to a configured provider (CLD-3145): the request the settings build is accepted by the model.
 * <b>Paid</b>: runs only with {@code -Dai.live.provider=<AIG_Provider_ID>}, never in a normal test run.
 */
@IntegrationTest
class LiveModelTest extends AbstractTestCase {

    private static final CLogger log = CLogger.getCLogger(LiveModelTest.class);
    private static final String SETTINGS = "{\"thinking\":\"adaptive\",\"effort\":\"low\",\"maxTokens\":1024}";

    @Test
    void theModelAcceptsTheRequestAndStreamsThinking() throws Exception {
        int providerId = Integer.getInteger("ai.live.provider", 0);
        assumeTrue(providerId > 0, "paid: set -Dai.live.provider=<AIG_Provider_ID> to run");
        MAIProvider provider = new MAIProvider(Env.getCtx(), providerId, null);
        assertThat(provider.get_ID()).as("provider " + providerId).isEqualTo(providerId);
        int tableId = MTable.getTable_ID("AIG_Provider");
        int existing = DB.getSQLValueEx(null, "SELECT MAX(AD_Dataset_ID) FROM AD_Dataset WHERE Value='ai.provider'"
            + " AND AD_Table_ID=? AND Record_ID=?", tableId, providerId);
        String before = existing > 0 ? DB.getSQLValueStringEx(null,
            "SELECT CAST(jsondata AS TEXT) FROM AD_Dataset WHERE AD_Dataset_ID=?", existing) : null;
        int docId = existing > 0 ? existing : temporarySettings(provider, tableId);
        if (existing > 0) {   // merge the test settings into the provider's own, restored below
            DB.executeUpdateEx("UPDATE AD_Dataset SET jsondata=jsondata || CAST(? AS JSONB) WHERE AD_Dataset_ID=?",
                new Object[] { SETTINGS, existing }, null);
            AIDatasets.reset();
        }
        try {
            LangChain4jProviderFactory.clearCache();
            String answer = LangChain4jProviderFactory.create(provider).chat("Reply with the single word OK.");
            log.log(Level.WARNING, "LIVE sync " + provider.getModelName() + ": " + answer);
            assertThat(answer).containsIgnoringCase("ok");

            StringBuilder thinking = new StringBuilder();
            StringBuilder text = new StringBuilder();
            CompletableFuture<ChatResponse> done = new CompletableFuture<>();
            LangChain4jProviderFactory.createStreaming(provider).chat(
                "Is 1001 a prime number? Think it through, then answer in one sentence.",
                new StreamingChatResponseHandler() {
                    @Override public void onPartialThinking(PartialThinking t) { thinking.append(t.text()); }
                    @Override public void onPartialResponse(String s) { text.append(s); }
                    @Override public void onCompleteResponse(ChatResponse r) { done.complete(r); }
                    @Override public void onError(Throwable e) { done.completeExceptionally(e); }
                });
            ChatResponse response = done.get(180, TimeUnit.SECONDS);
            log.log(Level.WARNING, "LIVE streaming " + provider.getModelName() + ": tokens " + response.tokenUsage()
                + ", thinking " + thinking.length() + " chars, answer: " + text);
            assertThat(text.toString()).containsIgnoringCase("7");   // 1001 = 7 * 11 * 13
            assertThat(thinking).as("adaptive thinking is shown as a summary").isNotEmpty();
        } finally {
            if (before != null) {
                DB.executeUpdateEx("UPDATE AD_Dataset SET jsondata=CAST(? AS JSONB) WHERE AD_Dataset_ID=?",
                    new Object[] { before, docId }, null);
            } else {
                DB.executeUpdateEx("DELETE FROM AD_Dataset WHERE AD_Dataset_ID=?", new Object[] { docId }, null);
            }
            {
                AIDatasets.reset();
                LangChain4jProviderFactory.clearCache();
            }
        }
    }

    /** A settings document with adaptive thinking and low effort, for a provider that has none */
    private int temporarySettings(MAIProvider provider, int tableId) {
        int id = DB.getNextID(provider.getAD_Client_ID(), "AD_Dataset", null);
        int schemaId = DB.getSQLValueEx(null, "SELECT AD_JsonSchema_ID FROM AD_JsonSchema WHERE Value=?",
            AIDatasets.PROVIDER_SCHEMA);
        DB.executeUpdateEx("INSERT INTO AD_Dataset (AD_Dataset_ID,AD_Dataset_UU,AD_Client_ID,AD_Org_ID,IsActive,Created,"
            + "CreatedBy,Updated,UpdatedBy,Value,Name,AD_Table_ID,Record_ID,AD_JsonSchema_ID,DatasetType,Revision,jsondata) "
            + "VALUES (?,generate_uuid(),?,0,'Y',statement_timestamp(),100,statement_timestamp(),100,?,?,?,?,?,'D',1,"
            + "CAST(? AS JSONB))", new Object[] { id, provider.getAD_Client_ID(), AIDatasets.PROVIDER_DOCUMENT,
                AIDatasets.PROVIDER_DOCUMENT, tableId, provider.get_ID(), schemaId, SETTINGS }, null);
        AIDatasets.reset();
        return id;
    }
}
