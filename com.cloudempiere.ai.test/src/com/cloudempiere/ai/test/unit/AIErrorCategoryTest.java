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

import java.net.SocketTimeoutException;

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.error.AIErrorHandler;
import com.cloudempiere.ai.observability.CostGuard;
import com.cloudempiere.ai.provider.langchain4j.AIAccessDeniedException;
import com.cloudempiere.ai.provider.langchain4j.AIService.ChatResult;
import com.cloudempiere.ai.test.categories.UnitTest;

/**
 * CLD-3137: every failure reaches the user as the friendly message of its category, the same in the chat
 * (a {@link ChatResult} error, which the widget turns into an exception with its cause) and in streaming (the
 * stream callback's exception, which wraps the original). One test per category the issue names: provider
 * error, timeout, budget and access refusal.
 */
@UnitTest
public class AIErrorCategoryTest {

    private static final String BUDGET_TEXT = "Daily AI budget exceeded. Used: 500.00 of 500.00";

    /** What the chat widget does with a {@link ChatResult} error. */
    private static Exception fromChat(ChatResult result) {
        return new Exception(result.getResponse(), result.getCause());
    }

    /** What AIService's stream callback reports for a provider failure. */
    private static Exception fromStream(Throwable error) {
        return new Exception(error.getMessage(), error);
    }

    private static String friendly(Throwable error) {
        return AIErrorHandler.fallbackMessage(AIErrorHandler.categorizeError(error));
    }

    @Test
    void aChatWithoutProviderIsAccessDeniedOrConfiguration() {
        // AIChatWidget.noProviderError (CLD-3132)
        assertThat(AIErrorHandler.categorizeError(new AIAccessDeniedException()))
            .isEqualTo(AIErrorHandler.CATEGORY_ACCESS_DENIED);
        assertThat(AIErrorHandler.categorizeError(
            new IllegalStateException("AI provider not configured for this tenant: no active default provider")))
            .isEqualTo(AIErrorHandler.CATEGORY_CONFIGURATION);
    }

    @Test
    void providerErrorIsServiceUnavailable() {
        Exception error = fromStream(new RuntimeException("status code: 529, overloaded_error: Overloaded"));

        assertThat(AIErrorHandler.categorizeError(error)).isEqualTo(AIErrorHandler.CATEGORY_SERVICE_UNAVAILABLE);
        assertThat(friendly(error)).contains("temporarily unavailable");
    }

    @Test
    void providerHttpCodeCountsOnlyAsWholeNumber() {
        assertThat(AIErrorHandler.categorizeError(new RuntimeException("HTTP 503 from bedrock-runtime")))
            .isEqualTo(AIErrorHandler.CATEGORY_SERVICE_UNAVAILABLE);
        assertThat(AIErrorHandler.categorizeError(new RuntimeException("Order 15003 could not be parsed")))
            .isEqualTo(AIErrorHandler.CATEGORY_GENERIC);
        assertThat(AIErrorHandler.categorizeError(new RuntimeException("Amount 500.00 is not valid")))
            .as("an amount is not an HTTP code").isEqualTo(AIErrorHandler.CATEGORY_GENERIC);
    }

    @Test
    void timeoutIsFoundByTypeInsideTheStreamError() {
        Exception error = fromStream(new RuntimeException("I/O error", new SocketTimeoutException("Read")));

        assertThat(AIErrorHandler.categorizeError(error)).isEqualTo(AIErrorHandler.CATEGORY_TIMEOUT);
        assertThat(friendly(error)).contains("took too long");
    }

    @Test
    void budgetRefusalInChatIsBudgetNotServerError() {
        // the amount 500 used to match the HTTP 500 check
        CostGuard.BudgetExceededException refusal =
            new CostGuard.BudgetExceededException(BUDGET_TEXT, CostGuard.BudgetType.DAILY);
        Exception error = fromChat(ChatResult.error("I cannot process this request: " + BUDGET_TEXT, 0, refusal));

        assertThat(AIErrorHandler.categorizeError(error)).isEqualTo(AIErrorHandler.CATEGORY_BUDGET_EXCEEDED);
        assertThat(friendly(error)).contains("budget limit");
    }

    @Test
    void budgetRefusalInStreamIsBudget() {
        Exception error = fromStream(new RuntimeException("Budget exceeded: " + BUDGET_TEXT));

        assertThat(AIErrorHandler.categorizeError(error)).isEqualTo(AIErrorHandler.CATEGORY_BUDGET_EXCEEDED);
    }

    @Test
    void rateLimitInChatKeepsItsCategory() {
        CostGuard.RateLimitExceededException refusal = new CostGuard.RateLimitExceededException(
            "AI request rate limit exceeded. Please wait before making more requests.", 10);
        ChatResult result = ChatResult.error("Please wait a moment before sending another message.", 0, refusal);
        // the widget's chat path, and AIService's batch fallback of the streaming chat
        Exception inChat = fromChat(result);
        Exception inBatchStream = fromStream(new RuntimeException(result.getResponse(), result.getCause()));

        assertThat(AIErrorHandler.categorizeError(inChat)).isEqualTo(AIErrorHandler.CATEGORY_RATE_LIMIT);
        assertThat(AIErrorHandler.categorizeError(inBatchStream)).isEqualTo(AIErrorHandler.CATEGORY_RATE_LIMIT);
    }

    @Test
    void accessRefusalHasItsOwnMessage() {
        Exception inStream = fromStream(new AIAccessDeniedException());
        Exception inChat = fromChat(ChatResult.error(AIAccessDeniedException.MESSAGE, 0, new AIAccessDeniedException()));
        Exception textOnly = new Exception(AIAccessDeniedException.MESSAGE);

        assertThat(AIErrorHandler.categorizeError(inStream)).isEqualTo(AIErrorHandler.CATEGORY_ACCESS_DENIED);
        assertThat(AIErrorHandler.categorizeError(inChat)).isEqualTo(AIErrorHandler.CATEGORY_ACCESS_DENIED);
        assertThat(AIErrorHandler.categorizeError(textOnly)).isEqualTo(AIErrorHandler.CATEGORY_ACCESS_DENIED);
        assertThat(friendly(inStream)).contains("role").doesNotContain("Try again");
    }

    @Test
    void everyCategoryHasItsOwnFriendlyMessageAndKey() {
        String[] categories = { AIErrorHandler.CATEGORY_RATE_LIMIT, AIErrorHandler.CATEGORY_TIMEOUT,
            AIErrorHandler.CATEGORY_CONTENT_FILTER, AIErrorHandler.CATEGORY_CONFIGURATION,
            AIErrorHandler.CATEGORY_CONTEXT_LENGTH, AIErrorHandler.CATEGORY_SERVICE_UNAVAILABLE,
            AIErrorHandler.CATEGORY_BUDGET_EXCEEDED, AIErrorHandler.CATEGORY_ACCESS_DENIED };
        String generic = AIErrorHandler.fallbackMessage(AIErrorHandler.CATEGORY_GENERIC);

        for (String category : categories) {
            assertThat(AIErrorHandler.fallbackMessage(category)).as(category)
                .isNotEqualTo(generic).contains("What you can do");
            assertThat(AIErrorHandler.messageKey(category)).as(category)
                .isNotEqualTo(AIErrorHandler.messageKey(AIErrorHandler.CATEGORY_GENERIC));
        }
    }
}
