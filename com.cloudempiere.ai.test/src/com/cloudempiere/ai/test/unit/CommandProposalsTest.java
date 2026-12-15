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

import java.util.List;
import java.util.Optional;
import java.util.Properties;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.provider.langchain4j.tools.RuntimeToolContext;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolProposal;
import com.cloudempiere.ai.test.categories.UnitTest;
import com.cloudempiere.ai.test.unit.CommandToolsTest.Dispatch;
import com.cloudempiere.ai.test.unit.CommandToolsTest.Dispatcher;
import com.cloudempiere.ai.test.unit.CommandToolsTest.FakeCommand;
import com.cloudempiere.ai.test.unit.CommandToolsTest.Registry;
import com.cloudempiere.command.CommandContext;
import com.cloudempiere.command.CommandResult;
import com.cloudempiere.command.Mode;
import com.cloudempiere.command.UserError;
import com.cloudempiere.command.ai.CommandProposalProvider;
import com.cloudempiere.command.ai.CommandResults;

/**
 * The Apply button of a command tool (com.cloudempiere.command.ai, AI ADR-064 decision 2, CLD-3167), without a
 * database: a validated draft becomes a proposal, and the person's click dispatches it in APPLY with no AI actor.
 */
@UnitTest
public class CommandProposalsTest {

    private static final RuntimeToolContext CHAT = new RuntimeToolContext(RuntimeToolContext.CHAT, 1000000, 1000001);

    private static final String DRAFT = "{\"summary\":\"Late delivery\",\"customer\":\"Joe Block\"}";
    private static final String PLAN = "{\"summary\":\"Late delivery\",\"customer\":{\"id\":118,\"value\":\"JoeBlock\","
            + "\"name\":\"Joe Block\"},\"requestType\":{\"id\":100,\"name\":\"Complaint\"},\"priority\":\"medium\"}";

    private final Registry registry = new Registry(new FakeCommand("request.create", List.of("R_Request")),
            new FakeCommand("bp.find", List.of()));
    private final Dispatcher dispatcher = new Dispatcher();
    private final CommandProposalProvider provider = new CommandProposalProvider(registry, dispatcher);

    private static String validated(CommandResult result) {
        return CommandResults.toToolResult(result);
    }

    private Optional<ToolProposal> propose(String tool, String result) {
        return provider.propose(new Properties(), CHAT, tool, DRAFT, result);
    }

    @Test
    void aValidatedDraftBecomesAProposalWithItsPlan() {
        ToolProposal proposal = propose("request_create", validated(CommandResult.ok(PLAN))).orElseThrow();

        assertThat(proposal.tables()).containsExactly("R_Request");
        assertThat(proposal.lines()).containsExactly("Summary: Late delivery", "Customer: Joe Block",
                "Priority: medium", "Request type: Complaint");
        assertThat(dispatcher.calls).as("proposing never runs the command").isEmpty();
    }

    @Test
    void aDraftWithErrorsOffersNothing() {
        String result = validated(CommandResult.error(UserError.of(UserError.AMBIGUOUS, "Several partners")));

        assertThat(propose("request_create", result)).isEmpty();
    }

    @Test
    void aRefusalOffersNothing() {
        assertThat(propose("request_create", validated(CommandResult.denied("No access")))).isEmpty();
    }

    @Test
    void aReadOnlyCommandOffersNothing() {
        assertThat(propose("bp_find", validated(CommandResult.ok("{\"id\":1}")))).isEmpty();
    }

    @Test
    void anotherToolOffersNothing() {
        assertThat(propose("query_database", "{\"status\":\"OK\",\"plan\":{}}")).isEmpty();
        assertThat(propose("request_create", "not json")).isEmpty();
    }

    @Test
    void applyDispatchesTheSameDraftForThePersonOnTheChatPreparedByTheAiUser() {
        Properties ctx = new Properties();
        ToolProposal proposal = provider.propose(ctx, CHAT, "request_create", DRAFT,
                validated(CommandResult.ok(PLAN))).orElseThrow();
        dispatcher.result = CommandResult.ok(new JSONObject(PLAN).put("id", 1000042).put("documentNo", "10042")
            .toString());

        ToolProposal.Outcome outcome = proposal.apply(ctx);

        assertThat(dispatcher.calls).containsExactly(
                new Dispatch("request.create", Mode.APPLY, CommandContext.CHANNEL_CHAT, DRAFT, ctx, 0, 1000001));
        assertThat(outcome).isEqualTo(new ToolProposal.Outcome(true, "Saved: 10042", "R_Request", 1000042));
    }

    @Test
    void aRefusedApplyTellsThePersonWhy() {
        ToolProposal proposal = propose("request_create", validated(CommandResult.ok(PLAN))).orElseThrow();
        dispatcher.result = CommandResult.denied("Your role may not create requests");

        ToolProposal.Outcome outcome = proposal.apply(new Properties());

        assertThat(outcome.ok()).isFalse();
        assertThat(outcome.message()).isEqualTo("Your role may not create requests");
        assertThat(outcome.recordId()).isZero();
    }
}
