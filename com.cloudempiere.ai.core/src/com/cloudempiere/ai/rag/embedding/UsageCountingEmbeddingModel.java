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
package com.cloudempiere.ai.rag.embedding;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

import org.compiere.util.CLogger;
import org.compiere.util.Env;

import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.observability.UsageRecorder;
import com.cloudempiere.ai.provider.langchain4j.LangChain4jProviderFactory;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;

/**
 * The RAG embedding model (of the System default AI provider, ADR-066) that counts the tokens it embeds, so a search,
 * an ingestion run and a save write one AI usage row each (ADR-065, CLD-3136). Providers that report no token usage
 * are estimated at 4 characters per token, as streaming chat does.
 */
public class UsageCountingEmbeddingModel implements EmbeddingModel {

    private static final CLogger log = CLogger.getCLogger(UsageCountingEmbeddingModel.class);

    /** Tests only: replaces the provider's model, so ingestion runs without an embedding service */
    private static volatile EmbeddingModel testModel;

    private final EmbeddingModel delegate;
    private final int providerId;
    private final AtomicLong inputTokens = new AtomicLong();
    private final AtomicInteger calls = new AtomicInteger();
    private final long startMillis = System.currentTimeMillis();

    public UsageCountingEmbeddingModel(EmbeddingModel delegate, int providerId) {
        this.delegate = delegate;
        this.providerId = providerId;
    }

    /**
     * The RAG embedding model, wrapped for counting: the System default provider's, for every tenant, so all vectors
     * come from one model and can be compared (ADR-066). Tenants' own providers serve the chat, not RAG.
     *
     * @return the model, or null when no System provider is configured or it has no embedding model
     */
    public static UsageCountingEmbeddingModel forRag(Properties ctx) {
        EmbeddingModel test = testModel;
        if (test != null) {
            return new UsageCountingEmbeddingModel(test, 0);
        }
        try {
            MAIProvider provider = MAIProvider.getSystemDefault(ctx, null);
            if (provider == null) {
                log.warning("No active System AI provider - RAG embedding not available");
                return null;
            }
            // cached per provider; the factory drops the entry when the provider changes
            EmbeddingModel model = LangChain4jProviderFactory.getOrCreateEmbeddingModel(provider);
            return model == null ? null : new UsageCountingEmbeddingModel(model, provider.getAIG_Provider_ID());
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to create embedding model", e);
            return null;
        }
    }

    /** Tests only: run ingestion and search with {@code model}; null restores the provider's model. */
    public static void setTestModel(EmbeddingModel model) {
        testModel = model;
    }

    @Override
    public Response<Embedding> embed(String text) {
        return embed(TextSegment.from(text));
    }

    @Override
    public Response<Embedding> embed(TextSegment segment) {
        Response<List<Embedding>> all = embedAll(List.of(segment));
        return Response.from(all.content().get(0), all.tokenUsage(), all.finishReason());
    }

    @Override
    public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
        Response<List<Embedding>> response = delegate.embedAll(new ArrayList<>(segments));
        calls.incrementAndGet();
        TokenUsage usage = response.tokenUsage();
        if (usage != null && usage.inputTokenCount() != null) {
            inputTokens.addAndGet(usage.inputTokenCount());
        } else {
            long chars = 0;
            for (TextSegment s : segments) {
                chars += s.text().length();
            }
            inputTokens.addAndGet(Math.max(1, chars / 4));
        }
        return response;
    }

    @Override
    public int dimension() {
        return delegate.dimension();
    }

    @Override
    public String modelName() {
        return delegate.modelName();
    }

    public long getInputTokens() {
        return inputTokens.get();
    }

    public int getCalls() {
        return calls.get();
    }

    /**
     * Writes one usage row for what this counter embedded; nothing when it embedded nothing. Never throws.
     *
     * @param agentName {@code rag-search}, {@code rag-ingest:<source type>} or {@code rag-embed:<source type>}
     */
    public void record(Properties ctx, String agentName) {
        if (calls.get() == 0) {
            return;
        }
        UsageRecorder.Usage usage = new UsageRecorder.Usage();
        usage.userId = Env.getAD_User_ID(ctx);
        usage.roleId = Env.getAD_Role_ID(ctx);
        usage.providerId = providerId;
        usage.agentName = agentName;
        usage.agentType = "EMBEDDING";
        usage.requestType = "EMBEDDING";
        usage.modelName = modelName();
        usage.inputTokens = inputTokens.get();
        usage.latencyMs = System.currentTimeMillis() - startMillis;
        UsageRecorder.record(ctx, usage);
    }
}
