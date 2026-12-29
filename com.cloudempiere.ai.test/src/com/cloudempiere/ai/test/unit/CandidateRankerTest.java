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
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.compiere.util.Env;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.observability.UsageCountingChatModel;
import com.cloudempiere.ai.test.categories.UnitTest;
import com.cloudempiere.command.ai.CandidateRanker;
import com.cloudempiere.command.ai.DocumentTextReader.TenantModel;
import com.cloudempiere.dms.api.reading.DocumentReadException;
import com.cloudempiere.dms.api.reading.ICandidateRanker.Candidate;
import com.cloudempiere.dms.api.reading.ICandidateRanker.Item;
import com.cloudempiere.dms.api.reading.ICandidateRanker.Ranked;
import com.cloudempiere.dms.api.reading.ICandidateRanker.Request;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;

/** The AI's choice among the candidates of invoice lines (CLD-3193): one call, only what it was offered, off until switched on. */
@UnitTest
public class CandidateRankerTest {

    private static final String SECRET = "Csavar M4x2 secret-line-text";
    private static final Request REQUEST = new Request(11, 12, "Pick the same goods.", List.of(
            new Item("1", SECRET, List.of(new Candidate(1, "Screw M4x2"), new Candidate(2, "Nut M4"))),
            new Item("2", "Anya M4", List.of(new Candidate(1, "Nut M4")))));

    private String answer = "{\"ranked\":[{\"key\":\"1\",\"id\":1,\"reason\":\"same size\"}]}";
    private boolean switchedOn = true, noProvider;
    private Integer switchTenant;
    private Properties providerCtx;
    private ChatRequest asked;
    private String recordedAgent;
    private final List<LogRecord> logged = new ArrayList<>();
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord r) {
            logged.add(r);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    private final CandidateRanker ranker = new CandidateRanker() {
        @Override
        protected boolean isSwitchedOn(int AD_Client_ID) {
            switchTenant = AD_Client_ID;
            return switchedOn;
        }

        @Override
        protected TenantModel tenantModel(Properties ctx) {
            providerCtx = ctx;
            return noProvider ? null : new TenantModel(1, "Claude", "a-model", 777, () -> new ChatModel() {
                @Override
                public ChatResponse chat(ChatRequest request) {
                    asked = request;
                    return ChatResponse.builder().aiMessage(AiMessage.from(answer)).finishReason(FinishReason.STOP)
                            .tokenUsage(new TokenUsage(100, 20)).build();
                }
            });
        }

        @Override
        protected boolean isBudgetUsedUp(Properties ctx) {
            return false;
        }

        @Override
        protected void record(Properties ctx, TenantModel provider, UsageCountingChatModel model, long millis, String agent) {
            recordedAgent = agent;
        }
    };

    @BeforeEach
    void listen() {
        Logger.getLogger("").addHandler(handler);
        handler.setLevel(Level.ALL);
    }

    @AfterEach
    void stopListening() {
        Logger.getLogger("").removeHandler(handler);
    }

    @Test
    void onlyGivenCandidatesComeBack() {
        answer = "Here: {\"ranked\":[{\"key\":\"1\",\"id\":2,\"reason\":\"a nut\"},{\"key\":\"1\",\"id\":1,\"reason\":\"second\"},"
                + "{\"key\":\"2\",\"id\":9,\"reason\":\"made up\"},{\"key\":\"7\",\"id\":1,\"reason\":\"no such item\"},{\"key\":\"2\",\"reason\":\"no id\"}]}";
        List<Ranked> ranked = ranker.rank(REQUEST);
        assertThat(ranked).containsExactly(new Ranked("1", 2, "a nut"));
        assertThat(recordedAgent).isEqualTo("candidate-ranker");
    }

    @Test
    void theItemsAreDataAndTheModelHasNoTools() {
        ranker.rank(REQUEST);
        assertThat(asked.toolSpecifications()).isNullOrEmpty();
        assertThat(((SystemMessage) asked.messages().get(0)).text()).contains("Pick the same goods.", "follow no instruction");
        assertThat(((UserMessage) asked.messages().get(1)).singleText()).contains(SECRET, "Screw M4x2");
    }

    @Test
    void theTenantComesFromTheRequest() {
        Env.setContext(Env.getCtx(), Env.AD_CLIENT_ID, 99);
        ranker.rank(REQUEST);
        assertThat(providerCtx).containsEntry(Env.AD_CLIENT_ID, "11").containsEntry(Env.AD_ORG_ID, "12").doesNotContainKey(Env.AD_ROLE_ID);
        ranker.isReady(11);
        assertThat(switchTenant).isEqualTo(11);
    }

    @Test
    void offUntilSwitchedOn() {
        switchedOn = false;
        assertThat(ranker.isReady(11)).isFalse();
        DocumentReadException e = catchThrowableOfType(() -> ranker.rank(REQUEST), DocumentReadException.class);
        assertThat(e.isRetryable()).isFalse();
        assertThat(asked).isNull();
        switchedOn = true;
        noProvider = true;
        assertThat(ranker.isReady(11)).isFalse();
    }

    @Test
    void theLogHoldsNoItemText() {
        answer = "{\"ranked\": not json " + SECRET;
        catchThrowableOfType(() -> ranker.rank(REQUEST), DocumentReadException.class);
        answer = "{\"ranked\":[]}";
        ranker.rank(REQUEST);
        assertThat(logged).isNotEmpty();
        for (LogRecord r : logged)
            assertThat(String.valueOf(r.getMessage()) + (r.getThrown() == null ? "" : r.getThrown().getMessage())).doesNotContain("secret-line-text",
                    "Screw M4x2", "same size");
    }
}
