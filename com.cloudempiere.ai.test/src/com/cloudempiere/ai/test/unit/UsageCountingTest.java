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

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.observability.ModelPrices;
import com.cloudempiere.ai.observability.UsageCountingChatModel;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.AiServices;

/**
 * Token counting and prices of one AI request (ADR-013, CLD-3135).
 */
@UnitTest
@DisplayName("Usage counting and model prices")
class UsageCountingTest {

    interface Assistant {
        String chat(String message);
    }

    static class StockTools {
        final AtomicInteger calls = new AtomicInteger();

        @Tool("Quantity on hand of a product")
        int qtyOnHand(String product) {
            calls.incrementAndGet();
            return 7;
        }
    }

    /** First answer asks for the tool, the second (after the tool result) is the text; each reports its tokens. */
    static class ToolRoundModel implements ChatModel {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ChatResponse doChat(ChatRequest request) {
            calls.incrementAndGet();
            boolean toolAnswered = request.messages().stream().anyMatch(m -> m instanceof ToolExecutionResultMessage);
            if (!toolAnswered) {
                ToolExecutionRequest tool = ToolExecutionRequest.builder()
                    .id("t1").name("qtyOnHand").arguments("{\"arg0\":\"Oak\"}").build();
                return ChatResponse.builder().aiMessage(AiMessage.from(List.of(tool)))
                    .tokenUsage(new TokenUsage(1000, 50)).modelName("claude-sonnet-4-20250514").build();
            }
            return ChatResponse.builder().aiMessage(AiMessage.from("7 on hand"))
                .tokenUsage(new TokenUsage(1200, 30)).modelName("claude-sonnet-4-20250514").build();
        }
    }

    @Nested
    @DisplayName("UsageCountingChatModel")
    class Counting {

        @Test
        void addsUpTheTokensOfEveryCallOfOneRequest() {
            ToolRoundModel model = new ToolRoundModel();
            StockTools tools = new StockTools();
            UsageCountingChatModel counted = new UsageCountingChatModel(model);
            Assistant assistant = AiServices.builder(Assistant.class).chatModel(counted).tools(tools).build();

            String answer = assistant.chat("How many Oak trees?");

            assertThat(answer).isEqualTo("7 on hand");
            assertThat(tools.calls).hasValue(1);
            assertThat(counted.getCalls()).isEqualTo(2);
            assertThat(counted.getInputTokens()).isEqualTo(2200);
            assertThat(counted.getOutputTokens()).isEqualTo(80);
            assertThat(counted.getModelName()).isEqualTo("claude-sonnet-4-20250514");
        }

        @Test
        void countsNothingWhenTheProviderReportsNoUsage() {
            ChatModel model = new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest request) {
                    return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
                }
            };
            UsageCountingChatModel counted = new UsageCountingChatModel(model);

            counted.chat("hi");

            assertThat(counted.getCalls()).isEqualTo(1);
            assertThat(counted.getInputTokens()).isZero();
            assertThat(counted.getOutputTokens()).isZero();
            assertThat(counted.getModelName()).isNull();
        }
    }

    @Nested
    @DisplayName("ModelPrices")
    class Prices {

        @Test
        void costIsUsdPerMillionTokensInMicrodollars() {
            ModelPrices.Rates sonnet = new ModelPrices.Rates(new BigDecimal("3"), new BigDecimal("15"), "test");
            // 2200 * 3 + 80 * 15 = 7800 microdollars
            assertThat(ModelPrices.costMicrodollars(sonnet, 2200, 80)).isEqualTo(7800);
        }

        @Test
        void costRoundsUpFractionsOfAMicrodollar() {
            ModelPrices.Rates haiku = new ModelPrices.Rates(new BigDecimal("0.25"), new BigDecimal("1.25"), "test");
            // 3 * 0.25 + 1 * 1.25 = 2.0; 1 * 0.25 = 0.25 -> 1
            assertThat(ModelPrices.costMicrodollars(haiku, 3, 1)).isEqualTo(2);
            assertThat(ModelPrices.costMicrodollars(haiku, 1, 0)).isEqualTo(1);
        }

        @Test
        void builtInRatesMatchTheFormerHardCodedPrices() {
            assertThat(ModelPrices.defaultRates("claude-opus-4").inputPerMillion).isEqualByComparingTo("15");
            assertThat(ModelPrices.defaultRates("claude-3-haiku").outputPerMillion).isEqualByComparingTo("1.25");
            assertThat(ModelPrices.defaultRates("claude-sonnet-4").inputPerMillion).isEqualByComparingTo("3");
            assertThat(ModelPrices.defaultRates("gpt-4o-mini").inputPerMillion).isEqualByComparingTo("0.15");
            assertThat(ModelPrices.defaultRates("gpt-4o").outputPerMillion).isEqualByComparingTo("15");
            assertThat(ModelPrices.defaultRates("llama3.1").inputPerMillion).isZero();
            assertThat(ModelPrices.defaultRates(null).inputPerMillion).isEqualByComparingTo("3");
        }

        @Test
        void embeddingModelsArePricedAsEmbeddingsNotAsChat() {
            assertThat(ModelPrices.defaultRates("amazon.titan-embed-text-v2:0").inputPerMillion).isEqualByComparingTo("0.02");
            assertThat(ModelPrices.defaultRates("text-embedding-3-small").inputPerMillion).isEqualByComparingTo("0.02");
            assertThat(ModelPrices.defaultRates("text-embedding-3-small").outputPerMillion).isZero();
        }

        @Test
        void centsRoundUpSoSmallRequestsAreNotLost() {
            assertThat(ModelPrices.centsFromMicrodollars(0)).isZero();
            assertThat(ModelPrices.centsFromMicrodollars(1)).isEqualTo(1);
            assertThat(ModelPrices.centsFromMicrodollars(10_000)).isEqualTo(1);
            assertThat(ModelPrices.centsFromMicrodollars(10_001)).isEqualTo(2);
        }
    }
}
