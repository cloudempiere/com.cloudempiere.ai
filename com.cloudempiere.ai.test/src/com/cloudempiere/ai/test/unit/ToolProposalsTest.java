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

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.guardrails.ExecutionGuard;
import com.cloudempiere.ai.provider.langchain4j.tools.IToolProposalProvider;
import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeToolContext;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposal;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposals;
import com.cloudempiere.ai.test.categories.UnitTest;

/**
 * CLD-3167, AI ADR-064 decision 2: a tool call that prepared a change becomes an Apply button in the chat, gated by
 * {@link ExecutionGuard}.
 */
@UnitTest
public class ToolProposalsTest {

    private static final RuntimeToolContext CHAT = new RuntimeToolContext(RuntimeToolContext.CHAT, 1000000, 1000001);

    record Proposal(String action, List<String> tables, BigDecimal amount) implements ToolProposal {
        @Override
        public String title() {
            return "New request";
        }

        @Override
        public List<String> lines() {
            return List.of("Summary: late delivery");
        }

        @Override
        public Outcome apply(Properties ctx) {
            throw new AssertionError("finding a proposal never applies it");
        }
    }

    private static IToolProposalProvider proposing(String tool, ToolProposal proposal) {
        return (ctx, call, toolName, arguments, result) -> tool.equals(toolName) ? Optional.of(proposal) : Optional.empty();
    }

    private static Optional<ToolProposals.Offer> find(List<IToolProposalProvider> providers, String tool) {
        return ToolProposals.find(providers, new ExecutionGuard(), new Properties(), CHAT, tool, "{}", "{}");
    }

    @Test
    void aSingleRecordChangeMayBeApplied() {
        Proposal proposal = new Proposal("SAVE", List.of("R_Request"), null);

        Optional<ToolProposals.Offer> offer = find(List.of(proposing("request_create", proposal)), "request_create");

        assertThat(offer).isPresent();
        assertThat(offer.get().applicable()).isTrue();
        assertThat(offer.get().proposal()).isSameAs(proposal);
    }

    @Test
    void aCallThatPreparedNothingOffersNothing() {
        assertThat(find(List.of(proposing("request_create", new Proposal("SAVE", List.of("R_Request"), null))),
                "query_database")).isEmpty();
    }

    @Test
    void aProhibitedActionOffersNoButton() {
        Optional<ToolProposals.Offer> offer = find(
                List.of(proposing("t", new Proposal("DROP_TABLE", List.of("R_Request"), null))), "t");

        assertThat(offer.get().applicable()).isFalse();
        assertThat(offer.get().reason()).isEqualTo(ToolProposals.MSG_NOT_ALLOWED);
    }

    @Test
    void aChangeThatNeedsASupervisorOffersNoButton() {
        Optional<ToolProposals.Offer> offer = find(
                List.of(proposing("t", new Proposal("SAVE", List.of("R_Request"), new BigDecimal("1000000")))), "t");

        assertThat(offer.get().applicable()).isFalse();
        assertThat(offer.get().reason()).isEqualTo(ToolProposals.MSG_NEEDS_SUPERVISOR);
    }

    @Test
    void aProposalWithoutTablesIsStillAssessed() {
        Optional<ToolProposals.Offer> offer = find(List.of(proposing("t", new Proposal("DROP_TABLE", List.of(), null))),
                "t");

        assertThat(offer.get().applicable()).isFalse();
    }

    @Test
    void theDraftTheModelEndedWithIsTheOneOffered() {
        java.util.Map<String, ToolProposals.Offer> proposals = new java.util.LinkedHashMap<>();
        ToolProposals.Offer first = new ToolProposals.Offer(new Proposal("SAVE", List.of("R_Request"), null), true,
                null);
        ToolProposals.Offer second = new ToolProposals.Offer(new Proposal("SAVE", List.of("R_Request"), null), true,
                null);
        ToolProposals.Offer other = new ToolProposals.Offer(new Proposal("SAVE", List.of("C_Order"), null), true, null);

        ToolProposals.collect(proposals, "request_create", Optional.of(first));
        ToolProposals.collect(proposals, "order_create", Optional.of(other));
        ToolProposals.collect(proposals, "request_create", Optional.of(second));
        assertThat(proposals.values()).containsExactly(other, second);

        // validated again with errors: the model gave the draft up, so its Apply goes
        ToolProposals.collect(proposals, "request_create", Optional.empty());
        assertThat(proposals.values()).containsExactly(other);
    }

    @Test
    void aProviderThatFailsDoesNotHideTheOthers() {
        IToolProposalProvider failing = (ctx, call, toolName, arguments, result) -> {
            throw new IllegalStateException("broken");
        };
        Proposal proposal = new Proposal("SAVE", List.of("R_Request"), null);

        assertThat(find(List.of(failing, proposing("t", proposal)), "t")).isPresent();
    }
}
