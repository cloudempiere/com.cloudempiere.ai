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

import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.rag.RagService;
import com.cloudempiere.ai.rag.embedding.AIGEmbeddingStore;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.store.embedding.filter.Filter;

/**
 * Filters of the pgvector store on AIG_Embedding become SQL conditions, never silently nothing (CLD-3136).
 */
@UnitTest
@DisplayName("AIGEmbeddingStore SQL")
class AIGEmbeddingStoreSqlTest {

    @Test
    void tenantFilterIsANumericColumnCondition() {
        List<Object> params = new ArrayList<>();

        String sql = AIGEmbeddingStore.toSql(metadataKey("ad_client_id").isIn("11", "0"), params);

        assertThat(sql).isEqualTo("AD_Client_ID IN (CAST(? AS NUMERIC), CAST(? AS NUMERIC))");
        assertThat(params).containsExactly("11", "0");
    }

    @Test
    void sourceKeysUseTheirColumnsAndOtherKeysTheJsonMetadata() {
        List<Object> params = new ArrayList<>();
        Filter filter = metadataKey("ad_client_id").isEqualTo("11")
            .and(metadataKey("source_type").isEqualTo("knowledge_entry"))
            .and(metadataKey("topic").isNotEqualTo("HR"));

        String sql = AIGEmbeddingStore.toSql(filter, params);

        assertThat(sql).isEqualTo("((AD_Client_ID = CAST(? AS NUMERIC) AND SourceType = ?)"
            + " AND ((Metadata::jsonb->>'topic') IS NULL OR (Metadata::jsonb->>'topic') <> ?))");
        assertThat(params).containsExactly("11", "knowledge_entry", "HR");
    }

    @Test
    void orAndNotAreKept() {
        List<Object> params = new ArrayList<>();
        Filter filter = Filter.not(metadataKey("source_table").isEqualTo("K_Entry").or(metadataKey("source_id").isNotIn("1", "2")));

        String sql = AIGEmbeddingStore.toSql(filter, params);

        assertThat(sql).isEqualTo("NOT ((SourceTable = ? OR (SourceID IS NULL OR SourceID NOT IN (?, ?))))");
        assertThat(params).containsExactly("K_Entry", "1", "2");
    }

    @Test
    void unsupportedFiltersAreRefusedNotDropped() {
        assertThatThrownBy(() -> AIGEmbeddingStore.toSql(metadataKey("score").isGreaterThan(3), new ArrayList<>()))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void metadataKeysCannotInjectSql() {
        assertThatThrownBy(() -> AIGEmbeddingStore.toSql(metadataKey("x' OR '1'='1").isEqualTo("a"), new ArrayList<>()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void vectorsOfAnotherSizeAreRefused() {
        AIGEmbeddingStore store = new AIGEmbeddingStore(3, null);

        assertThat(store.toVector(Embedding.from(new float[] { 0.5f, -1f, 0f }))).isEqualTo("[0.5,-1.0,0.0]");
        assertThatThrownBy(() -> store.toVector(Embedding.from(new float[] { 1f, 2f })))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("2 dimensions");
    }

    @Test
    void removeAllWithoutAFilterIsRefused() {
        assertThatThrownBy(() -> new AIGEmbeddingStore(3, null).removeAll())
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void theFallbackSearchLeavesTheUsersLanguageOutButKeepsRowsWithoutOne() {
        // RagService: first the user's language, then the others (CLD-3132, ADR-071)
        List<Object> mine = new ArrayList<>();
        assertThat(AIGEmbeddingStore.toSql(RagService.languageFilter(metadataKey("ad_client_id").isIn("11", "0"),
            "sk_SK", true), mine)).endsWith("AND AD_Language = ?)");
        assertThat(mine).containsExactly("11", "0", "sk_SK");

        List<Object> others = new ArrayList<>();
        assertThat(AIGEmbeddingStore.toSql(RagService.languageFilter(metadataKey("ad_client_id").isIn("11", "0"),
            "sk_SK", false), others)).endsWith("AND (AD_Language IS NULL OR AD_Language <> ?))");
        assertThat(others).containsExactly("11", "0", "sk_SK");
    }
}
