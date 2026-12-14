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

import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

import org.adempiere.util.ServerContext;
import org.compiere.util.CLogger;
import org.compiere.util.Env;
import org.idempiere.test.AbstractTestCase;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.provider.langchain4j.LangChain4jProviderFactory;
import com.cloudempiere.ai.settings.AIDatasets;
import com.cloudempiere.ai.settings.ProviderSettings;
import com.cloudempiere.ai.test.categories.IntegrationTest;
import com.cloudempiere.core.base.dataset.Anchor;
import com.cloudempiere.core.base.dataset.Caller;
import com.cloudempiere.core.base.dataset.Datasets;
import com.cloudempiere.core.base.dataset.DocumentDataset;
import com.cloudempiere.core.base.dataset.Outcome;
import com.cloudempiere.core.base.dataset.StoredDocument;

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
        // merge the test settings into the provider's own document (or a new one), restored below
        int clientId = provider.getAD_Client_ID();
        Optional<StoredDocument> before = asTenant(clientId, () -> settings(provider).read())
            .filter(d -> d.getClientId() == clientId);
        JSONObject merged = new JSONObject(before.map(StoredDocument::getJson).orElse("{}"));
        new JSONObject(SETTINGS).toMap().forEach(merged::put);
        store(provider, merged.toString(), before.map(StoredDocument::getRevision).orElse(0));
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
            if (before.isPresent()) {
                store(provider, before.get().getJson(), asTenant(clientId, () -> settings(provider).read()).get().getRevision());
            } else {
                Outcome removed = asTenant(clientId, () -> {
                    DocumentDataset d = settings(provider);
                    return d.delete(d.read().map(StoredDocument::getRevision).orElse(0), Caller.ADMIN);
                });
                if (!removed.isOk()) {
                    log.warning("Test settings of provider " + provider.get_ID() + " not removed: " + removed.getErrors());
                }
            }
            AIDatasets.reset();
            LangChain4jProviderFactory.clearCache();
        }
    }

    /** The provider's settings document, in the provider's tenant (a System provider: the System document) */
    private static DocumentDataset settings(MAIProvider provider) {
        Anchor anchor = Anchor.of(MAIProvider.Table_Name, provider.get_ID(), null);
        return provider.getAD_Client_ID() == 0
            ? Datasets.asSystem().document(anchor, AIDatasets.PROVIDER_DOCUMENT, null)
            : Datasets.document(anchor, AIDatasets.PROVIDER_DOCUMENT, null);
    }

    private static void store(MAIProvider provider, String json, int expectedRevision) {
        Outcome outcome = asTenant(provider.getAD_Client_ID(),
            () -> settings(provider).write(ProviderSettings.SCHEMA_URI, json, expectedRevision, Caller.ADMIN));
        assertThat(outcome.isOk()).as("settings of provider " + provider.get_ID() + ": " + outcome.getErrors()).isTrue();
        AIDatasets.reset();
    }

    /** Runs with {@code clientId} as the thread's tenant, as the dataset API reads it from the context */
    private static <T> T asTenant(int clientId, Supplier<T> task) {
        Properties current = ServerContext.getCurrentInstance(); // the real one: Env.getCtx() is a wrapper of it
        Properties ctx = new Properties();
        ctx.putAll(current);
        Env.setContext(ctx, Env.AD_CLIENT_ID, clientId);
        ServerContext.setCurrentInstance(ctx);
        try {
            return task.get();
        } finally {
            ServerContext.setCurrentInstance(current);
        }
    }
}
