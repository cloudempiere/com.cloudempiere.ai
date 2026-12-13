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

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.rag.embedding.AIGEmbeddingStore;
import com.cloudempiere.ai.rag.embedding.UsageCountingEmbeddingModel;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;

/**
 * Embedding token counting and the stable row id of a source record (CLD-3136).
 */
@UnitTest
@DisplayName("RAG embedding usage and row ids")
class EmbeddingUsageTest {

    /** Returns one zero vector per segment and the given usage */
    private static EmbeddingModel model(TokenUsage usage) {
        return new EmbeddingModel() {
            @Override
            public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
                return Response.from(segments.stream().map(s -> Embedding.from(new float[] { 1f })).toList(), usage);
            }

            @Override
            public String modelName() {
                return "m";
            }
        };
    }

    private static Metadata source(String client, String table, String id) {
        return Metadata.from(Map.of("ad_client_id", client, "source_table", table, "source_id", id));
    }

    @Test
    void countsReportedTokensOverAllCalls() {
        UsageCountingEmbeddingModel counter = new UsageCountingEmbeddingModel(model(new TokenUsage(5, 0)), 1);
        counter.embed("a");
        counter.embed(TextSegment.from("b"));
        counter.embedAll(List.of(TextSegment.from("c"), TextSegment.from("d")));
        assertThat(counter.getCalls()).isEqualTo(3);
        assertThat(counter.getInputTokens()).isEqualTo(15);
        assertThat(counter.modelName()).isEqualTo("m");
    }

    @Test
    void estimatesFourCharactersPerTokenWhenTheProviderReportsNone() {
        UsageCountingEmbeddingModel counter = new UsageCountingEmbeddingModel(model(null), 1);
        counter.embed("x".repeat(40));
        counter.embed("y");
        assertThat(counter.getInputTokens()).isEqualTo(10 + 1);
    }

    @Test
    void sameTenantTableAndRecordGiveTheSameRowId() {
        String id = AIGEmbeddingStore.idFor(source("11", "K_Entry", "100"));
        assertThat(AIGEmbeddingStore.idFor(source("11", "K_Entry", "100"))).isEqualTo(id);
        assertThat(AIGEmbeddingStore.idFor(source("0", "K_Entry", "100"))).isNotEqualTo(id);
        assertThat(AIGEmbeddingStore.idFor(source("11", "AD_Window", "100"))).isNotEqualTo(id);
        assertThat(AIGEmbeddingStore.idFor(source("11", "K_Entry", "101"))).isNotEqualTo(id);
    }

    @Test
    void eachLanguageOfARecordGetsItsOwnRowIdAndARowWithoutOneKeepsItsId() {
        String none = AIGEmbeddingStore.idFor(source("11", "AD_Window", "100"));
        String english = AIGEmbeddingStore.idFor(Metadata.from(Map.of("ad_client_id", "11", "source_table", "AD_Window",
            "source_id", "100", "ad_language", "en_US")));
        String slovak = AIGEmbeddingStore.idFor(Metadata.from(Map.of("ad_client_id", "11", "source_table", "AD_Window",
            "source_id", "100", "ad_language", "sk_SK")));
        assertThat(english).isNotEqualTo(none).isNotEqualTo(slovak);
        // the id rows had before CLD-3132, so an old row is still found under it
        assertThat(none).isEqualTo(java.util.UUID.nameUUIDFromBytes("AIG_Embedding/11/AD_Window/100"
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString());
    }

    @Test
    void aSegmentWithoutSourceGetsARandomRowId() {
        Metadata none = Metadata.from(Map.of("ad_client_id", "11"));
        assertThat(AIGEmbeddingStore.idFor(none)).isNotEqualTo(AIGEmbeddingStore.idFor(none));
        assertThat(AIGEmbeddingStore.idFor(null)).hasSize(36);
    }
}
