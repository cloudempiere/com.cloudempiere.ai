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

import java.lang.reflect.Method;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.provider.langchain4j.LangChain4jProviderFactory;
import com.cloudempiere.ai.provider.langchain4j.LangChain4jProviderFactory.MessagesRequest;
import com.cloudempiere.ai.settings.AIDefaults;
import com.cloudempiere.ai.settings.ProviderSettings;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.model.chat.request.ChatRequestParameters;

/**
 * What a request to the model carries comes from the provider's settings alone (CLD-3145, ADR-070): the same settings
 * give the same request for any model, and a value that is not set is not sent.
 */
@UnitTest
public class ModelRequestTest {

    private static ProviderSettings settings(String json) {
        return ProviderSettings.parse(json, "test");
    }

    @Test
    void noSettingsSendNothingButTheAnswerLength() {
        MessagesRequest r = MessagesRequest.of(ProviderSettings.DEFAULTS, true);
        assertThat(r).isEqualTo(new MessagesRequest(null, null, null, AIDefaults.MAX_TOKENS, null, null));
    }

    @Test
    void adaptiveThinkingIsSummarizedWhereItIsShown() {
        ProviderSettings s = settings("{\"thinking\":\"adaptive\",\"effort\":\"high\"}");
        assertThat(MessagesRequest.of(s, true)).isEqualTo(new MessagesRequest("adaptive", null, "summarized",
            AIDefaults.MAX_TOKENS + 8192, null, Map.of("output_config", Map.of("effort", "high"))));
        assertThat(MessagesRequest.of(s, false).thinkingDisplay()).as("not shown: the model's default display").isNull();
    }

    @Test
    void budgetThinkingSendsTheBudgetAndTemperatureOne() {
        ProviderSettings s = settings("{\"thinking\":\"on\",\"effort\":\"low\",\"temperature\":0.2}");
        assertThat(MessagesRequest.of(s, true)).isEqualTo(new MessagesRequest("enabled", 2048, null,
            AIDefaults.MAX_TOKENS + 2048, AIDefaults.THINKING_TEMPERATURE, null));
    }

    @Test
    void withThinkingOffTheEffortAndTemperatureAreSentWhenSet() {
        ProviderSettings s = settings("{\"effort\":\"low\",\"temperature\":0.2,\"maxTokens\":2000}");
        assertThat(MessagesRequest.of(s, true)).isEqualTo(new MessagesRequest(null, null, null, 2000, 0.2,
            Map.of("output_config", Map.of("effort", "low"))));
    }

    @Test
    void thePathsThatDoNotShowThinkingRequestNone() {
        ProviderSettings s = settings("{\"thinking\":\"on\",\"effort\":\"high\",\"temperature\":0.2}").withoutThinking();
        MessagesRequest r = MessagesRequest.of(s, false);
        assertThat(r.thinkingType()).isNull();
        assertThat(r.budgetTokens()).isNull();
        assertThat(r.temperature()).as("the setting, not the thinking temperature").isEqualTo(0.2);
        assertThat(r.customParameters()).as("the effort counts again without budget thinking")
            .isEqualTo(Map.of("output_config", Map.of("effort", "high")));
        assertThat(r.maxTokens()).isEqualTo(AIDefaults.MAX_TOKENS);
    }

    @Test
    void bedrockAdaptiveThinkingGoesToReasoningConfig() throws Exception {
        ChatRequestParameters p = LangChain4jProviderFactory.bedrockParameters(
            settings("{\"thinking\":\"adaptive\",\"effort\":\"high\"}"), true);
        assertThat(fields(p))
            .containsEntry("reasoning_config", Map.of("type", "adaptive", "display", "summarized"))
            .containsEntry("output_config", Map.of("effort", "high"));
        assertThat(p.temperature()).isNull();
        assertThat(p.maxOutputTokens()).isEqualTo(AIDefaults.MAX_TOKENS + 8192);
        assertThat(fields(LangChain4jProviderFactory.bedrockParameters(settings("{\"thinking\":\"adaptive\"}"), false)))
            .containsExactly(Map.entry("reasoning_config", Map.of("type", "adaptive")));
    }

    @Test
    void bedrockBudgetThinking() throws Exception {
        ChatRequestParameters p = LangChain4jProviderFactory.bedrockParameters(
            settings("{\"thinking\":\"on\",\"effort\":\"medium\"}"), true);
        assertThat(fields(p)).containsKey("reasoning_config").doesNotContainKey("output_config");
        assertThat(p.temperature()).isEqualTo(AIDefaults.THINKING_TEMPERATURE);
        assertThat(p.maxOutputTokens()).isEqualTo(AIDefaults.MAX_TOKENS + 4096);
    }

    @Test
    void bedrockWithoutSettingsSendsNoExtraFields() throws Exception {
        ChatRequestParameters p = LangChain4jProviderFactory.bedrockParameters(ProviderSettings.DEFAULTS, true);
        assertThat(fields(p)).isNullOrEmpty();
        assertThat(p.temperature()).isNull();
        assertThat(p.maxOutputTokens()).isEqualTo(AIDefaults.MAX_TOKENS);
        assertThat(fields(LangChain4jProviderFactory.bedrockParameters(settings("{\"effort\":\"low\"}"), false)))
            .containsExactly(Map.entry("output_config", Map.of("effort", "low")));
    }

    /** BedrockChatRequestParameters.additionalModelRequestFields(); the Bedrock package is not exported to tests */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> fields(ChatRequestParameters p) throws Exception {
        Method m = p.getClass().getMethod("additionalModelRequestFields");
        return (Map<String, Object>) m.invoke(p);
    }
}
