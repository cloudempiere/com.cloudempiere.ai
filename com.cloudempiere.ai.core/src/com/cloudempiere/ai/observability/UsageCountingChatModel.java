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
package com.cloudempiere.ai.observability;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;

/**
 * Wraps the chat model of one request and adds up the tokens of every model call it makes, tool rounds included,
 * so the request is recorded as one usage row (ADR-013, CLD-3135). Create one per request; not shared.
 */
public class UsageCountingChatModel implements ChatModel {

    private final ChatModel delegate;
    private final AtomicLong inputTokens = new AtomicLong();
    private final AtomicLong outputTokens = new AtomicLong();
    private final AtomicInteger calls = new AtomicInteger();
    private volatile String modelName;

    public UsageCountingChatModel(ChatModel delegate) {
        this.delegate = delegate;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        return count(delegate.chat(request));
    }

    @Override
    public ChatResponse chat(ChatRequest request, ChatRequestOptions options) {
        return count(delegate.chat(request, options));
    }

    private ChatResponse count(ChatResponse response) {
        calls.incrementAndGet();
        if (response != null) {
            TokenUsage usage = response.tokenUsage();
            if (usage != null) {
                if (usage.inputTokenCount() != null) {
                    inputTokens.addAndGet(usage.inputTokenCount());
                }
                if (usage.outputTokenCount() != null) {
                    outputTokens.addAndGet(usage.outputTokenCount());
                }
            }
            if (response.modelName() != null) {
                modelName = response.modelName();
            }
        }
        return response;
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return delegate.defaultRequestParameters();
    }

    @Override
    public List<ChatModelListener> listeners() {
        return delegate.listeners();
    }

    @Override
    public ModelProvider provider() {
        return delegate.provider();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return delegate.supportedCapabilities();
    }

    /** Input tokens of all calls so far. */
    public long getInputTokens() {
        return inputTokens.get();
    }

    /** Output tokens of all calls so far. */
    public long getOutputTokens() {
        return outputTokens.get();
    }

    /** Model calls so far (1 plus one per tool round). */
    public int getCalls() {
        return calls.get();
    }

    /** Model name the provider reported, or null when it reported none. */
    public String getModelName() {
        return modelName;
    }
}
