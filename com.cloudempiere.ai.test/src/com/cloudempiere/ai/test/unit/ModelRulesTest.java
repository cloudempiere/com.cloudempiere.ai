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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.cloudempiere.ai.provider.langchain4j.LangChain4jProviderFactory;
import com.cloudempiere.ai.settings.AIDefaults;
import com.cloudempiere.ai.settings.ModelRules;
import com.cloudempiere.ai.settings.ProviderSettings;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.model.chat.request.ChatRequestParameters;

/**
 * What the request of a model carries (CLD-3145, ADR-070): adaptive thinking and effort from Claude 4.6 on,
 * no temperature from Claude 4.7 on, the old request for older Claude models and for models that are not Claude.
 */
@UnitTest
public class ModelRulesTest {

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        // model ID,                                   claude, adaptive, temperature
        "claude-opus-5-5,                               true,  true,  false",
        "claude-sonnet-5-5,                             true,  true,  false",
        "claude-haiku-5-5,                              true,  true,  false",
        "claude-fable-5-2,                              true,  true,  false",
        "claude-opus-4-7,                               true,  true,  false",
        "claude-sonnet-4-6,                             true,  true,  true",
        "claude-opus-4-6-v1,                            true,  true,  true",
        "claude-sonnet-4-5-20250929,                    true,  false, true",
        "claude-sonnet-4-20250514,                      true,  false, true",
        "claude-3-5-sonnet-20241022,                    true,  false, true",
        "anthropic.claude-3-5-sonnet-20241022-v2:0,     true,  false, true",
        "eu.anthropic.claude-sonnet-4-5-20250929-v1:0,  true,  false, true",
        "eu.anthropic.claude-opus-5-5,                  true,  true,  false",
        "global.anthropic.claude-opus-5-5,              true,  true,  false",
        "anthropic.claude-haiku-4-5-20251001-v1:0,      true,  false, true",
        "llama3.2,                                      false, false, true",
        "gpt-4o-mini,                                   false, false, true",
    })
    void rulesFollowTheModelId(String id, boolean claude, boolean adaptive, boolean temperature) {
        ModelRules r = ModelRules.of(id);
        assertThat(r.claude()).isEqualTo(claude);
        assertThat(r.adaptiveThinking()).isEqualTo(adaptive);
        assertThat(r.acceptsTemperature()).isEqualTo(temperature);
    }

    @Test
    void anUnknownModelKeepsTheOldRequest() {
        assertThat(ModelRules.of(null)).isEqualTo(ModelRules.OTHER);
        assertThat(ModelRules.OTHER.acceptsTemperature()).isTrue();
        assertThat(ModelRules.OTHER.adaptiveThinking()).isFalse();
    }

    @Test
    void theDefaultModelsAreCurrentClaudeModels() {
        for (String type : new String[] { "ANT", "ABE" }) {
            ModelRules r = ModelRules.of(AIDefaults.chatModel(type));
            assertThat(r.adaptiveThinking()).as(type).isTrue();
            assertThat(r.acceptsTemperature()).as(type).isFalse();
        }
    }

    @Test
    void temperatureIsLeftOutWhereTheModelRejectsIt() {
        ProviderSettings ps = ProviderSettings.parse("{\"temperature\":0.3}", "test");
        assertThat(LangChain4jProviderFactory.temperature("claude-opus-5-5", ps)).isNull();
        assertThat(LangChain4jProviderFactory.temperature("claude-sonnet-4-6", ps)).isEqualTo(0.3);
        assertThat(LangChain4jProviderFactory.temperature("llama3.2", ps)).isEqualTo(0.3);
    }

    @Test
    void effortGoesToOutputConfig() {
        assertThat(LangChain4jProviderFactory.anthropicEffort(ProviderSettings.DEFAULTS)).isNull();
        assertThat(LangChain4jProviderFactory.anthropicEffort(ProviderSettings.parse("{\"effort\":\"high\"}", "test")))
            .isEqualTo(Map.of("output_config", Map.of("effort", "high")));
    }

    @Test
    void bedrockSendsAdaptiveReasoningWithTheEffort() throws Exception {
        ProviderSettings ps = ProviderSettings.parse("{\"thinking\":\"on\",\"effort\":\"high\",\"temperature\":0.3}", "test");
        ChatRequestParameters p = LangChain4jProviderFactory.bedrockAdaptive("eu.anthropic.claude-opus-5-5", ps);
        assertThat(additionalFields(p))
            .containsEntry("reasoning_config", Map.of("type", "adaptive"))
            .containsEntry("output_config", Map.of("effort", "high"));
        assertThat(p.temperature()).as("no temperature while thinking").isNull();
        assertThat(p.maxOutputTokens()).isEqualTo(ps.answerMaxTokens() + ps.thinkingBudget());
    }

    @Test
    void bedrockWithoutThinkingOrEffortSendsNoReasoning() throws Exception {
        ChatRequestParameters p = LangChain4jProviderFactory.bedrockAdaptive("eu.anthropic.claude-opus-5-5",
            ProviderSettings.DEFAULTS);
        assertThat(additionalFields(p)).isNullOrEmpty();
        assertThat(p.temperature()).as("Claude 4.7 and later reject a temperature").isNull();
    }

    /** BedrockChatRequestParameters.additionalModelRequestFields(); the Bedrock package is not exported to tests */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> additionalFields(ChatRequestParameters p) throws Exception {
        Method m = p.getClass().getMethod("additionalModelRequestFields");
        return (Map<String, Object>) m.invoke(p);
    }
}
