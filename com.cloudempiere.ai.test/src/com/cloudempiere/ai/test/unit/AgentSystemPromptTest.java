/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                      *
 * Copyright (C) Cloudempiere, Inc. All Rights Reserved.                     *
 * This program is free software; you can redistribute it and/or modify it   *
 * under the terms version 2 of the GNU General Public License as published  *
 * by the Free Software Foundation. This program is distributed in the hope  *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied*
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.          *
 * See the GNU General Public License for more details.                      *
 * You should have received a copy of the GNU General Public License along   *
 * with this program; if not, write to the Free Software Foundation, Inc.,   *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                    *
 *****************************************************************************/
package com.cloudempiere.ai.test.unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.provider.langchain4j.AIService;
import com.cloudempiere.ai.provider.langchain4j.ERPAgent;
import com.cloudempiere.ai.provider.langchain4j.SimpleAgent;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;

/**
 * Non-streaming agents get the same system prompt as streaming (ADR-008, CLD-3139). Before CLD-3139 the batch
 * {@link ERPAgent} was built without a system message provider and ran with no system prompt.
 */
@UnitTest
@DisplayName("Agent system prompt")
class AgentSystemPromptTest {

    private static final String PROMPT = "Answer in Slovak. You are the CloudEmpiere ERP assistant.";

    /** Records every request and answers "ok". */
    static class RecordingModel implements ChatModel {
        final List<ChatRequest> requests = new ArrayList<>();

        @Override
        public ChatResponse doChat(ChatRequest request) {
            requests.add(request);
            return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
        }

        String systemPrompt() {
            List<ChatMessage> messages = requests.get(0).messages();
            assertThat(messages.get(0)).isInstanceOf(SystemMessage.class);
            return ((SystemMessage) messages.get(0)).text();
        }
    }

    @Test
    void erpAgentChatSendsTheSystemPrompt() {
        RecordingModel model = new RecordingModel();
        ERPAgent agent = AIService.agentBuilder(ERPAgent.class, model, PROMPT)
            .chatMemory(MessageWindowChatMemory.withMaxMessages(10))
            .build();

        agent.chat("s1", "hello");

        assertThat(model.systemPrompt()).isEqualTo(PROMPT);
    }

    @Test
    void erpAgentExecuteSendsTheSystemPrompt() {
        RecordingModel model = new RecordingModel();
        // as AIService.execute builds it: a fresh memory per call (ERPAgent declares @MemoryId)
        ERPAgent agent = AIService.agentBuilder(ERPAgent.class, model, PROMPT)
            .chatMemory(MessageWindowChatMemory.withMaxMessages(10))
            .build();

        agent.execute("list open orders");

        assertThat(model.systemPrompt()).isEqualTo(PROMPT);
    }

    @Test
    void simpleAgentUsesTheGivenPromptNotAFixedOne() {
        RecordingModel model = new RecordingModel();
        SimpleAgent agent = AIService.agentBuilder(SimpleAgent.class, model, PROMPT)
            .chatMemory(MessageWindowChatMemory.withMaxMessages(10))
            .build();

        agent.chat("s1", "hello");

        assertThat(model.systemPrompt()).isEqualTo(PROMPT);
    }

    @Test
    void anErpAgentWithoutMemoryCannotBeBuilt() {
        // pins why AIService.execute gives each call a memory: without one LangChain4j refuses ERPAgent
        RecordingModel model = new RecordingModel();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> AIService.agentBuilder(ERPAgent.class, model, PROMPT).build().execute("x"))
            .hasMessageContaining("ChatMemoryProvider");
    }
}
