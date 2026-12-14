/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 2025 Cloudempiere                                            *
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
package com.cloudempiere.ai.rag.embedding;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import org.compiere.model.MClient;
import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Language;
import org.compiere.util.Trx;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsIn;
import dev.langchain4j.store.embedding.filter.comparison.IsNotEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsNotIn;
import dev.langchain4j.store.embedding.filter.logical.And;
import dev.langchain4j.store.embedding.filter.logical.Not;
import dev.langchain4j.store.embedding.filter.logical.Or;

/**
 * pgvector store on the {@code AIG_Embedding} table (ADR-026, CLD-3136).
 *
 * <p>LangChain4j's {@code PgVectorEmbeddingStore} writes fixed columns ({@code embedding_id}, {@code text}) that
 * {@code AIG_Embedding} does not have, so it never stored anything there. This store writes the table's own columns
 * and fills the tenant and source columns from the metadata, so tenant filters are plain column conditions:
 * <table>
 * <caption>Metadata keys stored in columns</caption>
 * <tr><td>{@code ad_client_id}</td><td>AD_Client_ID</td></tr>
 * <tr><td>{@code ad_org_id}</td><td>AD_Org_ID</td></tr>
 * <tr><td>{@code createdby}</td><td>CreatedBy, UpdatedBy</td></tr>
 * <tr><td>{@code source_type} / {@code source_id} / {@code source_table}</td><td>SourceType / SourceID / SourceTable</td></tr>
 * <tr><td>{@code ad_language}</td><td>AD_Language</td></tr>
 * </table>
 * All metadata is also kept in {@code Metadata} as JSON; filters on other keys read it from there. The SQL works with
 * {@code AIG_Embedding_UU} and {@code Metadata} as VARCHAR (as the dictionary creates them) or as UUID and JSONB.
 *
 * <p>SQL runs on a raw JDBC connection (pooled, or the transaction's), so iDempiere's SQL conversion does not touch
 * the pgvector operators.
 */
public class AIGEmbeddingStore implements EmbeddingStore<TextSegment> {

    private static final CLogger log = CLogger.getCLogger(AIGEmbeddingStore.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    public static final String TABLE = "AIG_Embedding";

    /** Size of the {@code Embedding} column; embedding models are asked for this size (CLD-3136). */
    public static final int DEFAULT_DIMENSION = 1024;

    /** Metadata keys stored in their own column, and whether the column is numeric. */
    private static final Map<String, String> COLUMNS = Map.of(
        "ad_client_id", "AD_Client_ID",
        "ad_org_id", "AD_Org_ID",
        "source_type", "SourceType",
        "source_id", "SourceID",
        "source_table", "SourceTable",
        "ad_language", "AD_Language");
    private static final java.util.Set<String> NUMERIC = java.util.Set.of("ad_client_id", "ad_org_id");

    private final int dimension;
    private final String trxName;

    /**
     * @param dimension size of the {@code Embedding} column; vectors of another size are refused
     * @param trxName transaction, or null for auto-commit connections from the pool
     */
    public AIGEmbeddingStore(int dimension, String trxName) {
        this.dimension = dimension;
        this.trxName = trxName;
    }

    public int getDimension() {
        return dimension;
    }

    @Override
    public String add(Embedding embedding) {
        return add(embedding, null);
    }

    @Override
    public void add(String id, Embedding embedding) {
        addAll(List.of(id), List.of(embedding), null);
    }

    @Override
    public String add(Embedding embedding, TextSegment segment) {
        String id = UUID.randomUUID().toString();
        addAll(List.of(id), List.of(embedding), segment == null ? null : List.of(segment));
        return id;
    }

    @Override
    public List<String> addAll(List<Embedding> embeddings) {
        List<String> ids = generateIds(embeddings.size());
        addAll(ids, embeddings, null);
        return ids;
    }

    @Override
    public void addAll(List<String> ids, List<Embedding> embeddings, List<TextSegment> segments) {
        if (ids.size() != embeddings.size() || (segments != null && segments.size() != ids.size())) {
            throw new IllegalArgumentException("ids, embeddings and segments must have the same size");
        }
        String sql = "INSERT INTO " + TABLE + " (AIG_Embedding_UU, AD_Client_ID, AD_Org_ID, IsActive, Created,"
            + " CreatedBy, Updated, UpdatedBy, Embedding, TextSegment, TextSegmentHash, Metadata, SourceType, SourceID,"
            + " SourceTable, AD_Language)"
            + " VALUES (CAST(? AS UUID), ?, ?, 'Y', now(), ?, now(), ?, CAST(? AS vector), ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)"
            + " ON CONFLICT (AIG_Embedding_UU) DO UPDATE SET Embedding=EXCLUDED.Embedding,"
            + " TextSegment=EXCLUDED.TextSegment, TextSegmentHash=EXCLUDED.TextSegmentHash, Metadata=EXCLUDED.Metadata,"
            + " AD_Org_ID=EXCLUDED.AD_Org_ID, SourceType=EXCLUDED.SourceType, SourceID=EXCLUDED.SourceID,"
            + " SourceTable=EXCLUDED.SourceTable, AD_Language=EXCLUDED.AD_Language,"
            + " Updated=now(), UpdatedBy=EXCLUDED.UpdatedBy";
        run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < ids.size(); i++) {
                    TextSegment segment = segments == null ? null : segments.get(i);
                    Map<String, Object> meta = segment == null ? Map.of() : segment.metadata().toMap();
                    String text = segment == null ? "" : segment.text();
                    int userId = intValue(meta.get("createdby"), 0);
                    int p = 1;
                    ps.setString(p++, ids.get(i));
                    ps.setInt(p++, intValue(meta.get("ad_client_id"), 0));
                    ps.setInt(p++, intValue(meta.get("ad_org_id"), 0));
                    ps.setInt(p++, userId);
                    ps.setInt(p++, userId);
                    ps.setString(p++, toVector(embeddings.get(i)));
                    ps.setString(p++, text);
                    ps.setString(p++, sha256(text));
                    ps.setString(p++, JSON.writeValueAsString(meta));
                    ps.setString(p++, stringValue(meta.get("source_type")));
                    ps.setString(p++, stringValue(meta.get("source_id")));
                    ps.setString(p++, stringValue(meta.get("source_table")));
                    ps.setString(p++, stringValue(meta.get("ad_language")));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    @Override
    public EmbeddingSearchResult<TextSegment> search(EmbeddingSearchRequest request) {
        List<Object> params = new ArrayList<>();
        String vector = toVector(request.queryEmbedding());
        StringBuilder sql = new StringBuilder("SELECT AIG_Embedding_UU::text, TextSegment, Metadata::text,")
            .append(" Embedding <=> CAST(? AS vector) AS distance FROM ").append(TABLE)
            .append(" WHERE IsActive='Y'");
        params.add(vector);
        if (request.filter() != null) {
            sql.append(" AND ").append(toSql(request.filter(), params));
        }
        sql.append(" ORDER BY Embedding <=> CAST(? AS vector) LIMIT ?");
        params.add(vector);
        params.add(request.maxResults());

        List<EmbeddingMatch<TextSegment>> matches = run(conn -> {
            List<EmbeddingMatch<TextSegment>> list = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        double score = (2 - rs.getDouble(4)) / 2; // as RelevanceScore.fromCosineSimilarity(1 - d)
                        if (score < request.minScore()) {
                            continue;
                        }
                        Map<String, Object> meta = rs.getString(3) == null ? Map.of()
                            : readMetadata(rs.getString(3));
                        list.add(new EmbeddingMatch<>(score, rs.getString(1), null,
                            TextSegment.from(rs.getString(2), Metadata.from(meta))));
                    }
                }
            }
            return list;
        });
        return new EmbeddingSearchResult<>(matches);
    }

    @Override
    public void removeAll(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM " + TABLE + " WHERE AIG_Embedding_UU::text = ANY (CAST(? AS TEXT[]))")) {
                ps.setArray(1, conn.createArrayOf("text", ids.toArray()));
                ps.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public void removeAll(Filter filter) {
        List<Object> params = new ArrayList<>();
        String sql = "DELETE FROM " + TABLE + " WHERE " + toSql(filter, params);
        run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                bind(ps, params);
                ps.executeUpdate();
            }
            return null;
        });
    }

    /** Refused: deleting every tenant's embeddings at once is never what a caller of this store wants. */
    @Override
    public void removeAll() {
        throw new UnsupportedOperationException("removeAll() without a filter would delete every tenant's embeddings");
    }

    /**
     * SQL condition for a LangChain4j filter; values are added to {@code params}. Supports equal, not equal, in, not
     * in, and, or, not; other filters are refused rather than ignored, so a tenant filter can never drop out silently.
     */
    public static String toSql(Filter filter, List<Object> params) {
        if (filter instanceof And and) {
            return "(" + toSql(and.left(), params) + " AND " + toSql(and.right(), params) + ")";
        } else if (filter instanceof Or or) {
            return "(" + toSql(or.left(), params) + " OR " + toSql(or.right(), params) + ")";
        } else if (filter instanceof Not not) {
            return "NOT (" + toSql(not.expression(), params) + ")";
        } else if (filter instanceof IsEqualTo eq) {
            params.add(param(eq.key(), eq.comparisonValue()));
            return column(eq.key()) + " = " + placeholder(eq.key());
        } else if (filter instanceof IsNotEqualTo ne) {
            params.add(param(ne.key(), ne.comparisonValue()));
            return "(" + column(ne.key()) + " IS NULL OR " + column(ne.key()) + " <> " + placeholder(ne.key()) + ")";
        } else if (filter instanceof IsIn in) {
            return column(in.key()) + " IN (" + placeholders(in.key(), in.comparisonValues(), params) + ")";
        } else if (filter instanceof IsNotIn nin) {
            return "(" + column(nin.key()) + " IS NULL OR " + column(nin.key()) + " NOT IN ("
                + placeholders(nin.key(), nin.comparisonValues(), params) + "))";
        }
        throw new UnsupportedOperationException("Filter not supported by " + TABLE + ": " + filter);
    }

    private static String column(String key) {
        String column = COLUMNS.get(key);
        if (column != null) {
            return column;
        }
        if (!key.matches("[A-Za-z0-9_]+")) {
            throw new IllegalArgumentException("Invalid metadata key: " + key);
        }
        return "(Metadata::jsonb->>'" + key + "')";
    }

    private static String placeholder(String key) {
        return NUMERIC.contains(key) ? "CAST(? AS NUMERIC)" : "?";
    }

    private static String placeholders(String key, Collection<?> values, List<Object> params) {
        StringBuilder sb = new StringBuilder();
        for (Object value : values) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(placeholder(key));
            params.add(param(key, value));
        }
        return sb.toString();
    }

    private static Object param(String key, Object value) {
        return value == null ? null : value.toString();
    }

    private static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    /**
     * Stable row id of a source record: the same tenant, source table and record always give the same id, so a rerun
     * of the ingestion or a save of the record replaces its row instead of adding one (CLD-3136). A segment without
     * {@code source_table} and {@code source_id} gets a random id. The language ({@code ad_language}) is part of the id,
     * so each language of a record keeps its own row (CLD-3132); a row without a language keeps the id it had before.
     */
    public static String idFor(Metadata metadata) {
        Map<String, Object> m = metadata == null ? Map.of() : metadata.toMap();
        Object table = m.get("source_table");
        Object id = m.get("source_id");
        if (table == null || id == null) {
            return UUID.randomUUID().toString();
        }
        String key = TABLE + "/" + intValue(m.get("ad_client_id"), 0) + "/" + table + "/" + id;
        String language = stringValue(m.get("ad_language"));
        if (language != null && !language.isEmpty()) {
            key += "/" + language;
        }
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * Language of a tenant's own texts, such as its knowledge entries, which carry no language: the tenant's
     * AD_Language, else the base language.
     */
    public static String tenantLanguage(Properties ctx, int clientId) {
        String language = MClient.get(ctx, clientId).getAD_Language();
        return language == null || language.isEmpty() ? Language.getBaseAD_Language() : language;
    }

    /**
     * Adds or replaces the row of the segment's source record ({@link #idFor(Metadata)}) in any store.
     *
     * @return the row id
     */
    public static String addBySource(EmbeddingStore<TextSegment> store, Embedding embedding, TextSegment segment) {
        String id = idFor(segment.metadata());
        store.addAll(List.of(id), List.of(embedding), List.of(segment));
        return id;
    }

    /** pgvector text form, e.g. {@code [0.1,0.2]}; refuses a vector of the wrong size. */
    public String toVector(Embedding embedding) {
        float[] v = embedding.vector();
        if (v.length != dimension) {
            throw new IllegalArgumentException("Embedding has " + v.length + " dimensions, " + TABLE + " stores "
                + dimension + ": use an embedding model that returns " + dimension);
        }
        StringBuilder sb = new StringBuilder(v.length * 10).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readMetadata(String json) throws java.io.IOException {
        return JSON.readValue(json, LinkedHashMap.class);
    }

    private static int intValue(Object value, int dflt) {
        if (value == null) {
            return dflt;
        }
        try {
            return Integer.parseInt(value.toString().trim());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    /** @return the TextSegmentHash a row of this text holds (SHA-256, hex); lets a caller skip unchanged texts */
    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }

    @FunctionalInterface
    private interface Work<T> {
        T apply(Connection conn) throws Exception;
    }

    private <T> T run(Work<T> work) {
        Connection conn = null;
        boolean own = trxName == null;
        try {
            conn = own ? DB.getConnection() : Trx.get(trxName, false).getConnection();
            return work.apply(conn);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            log.warning(TABLE + ": " + e.getMessage());
            throw new IllegalStateException(TABLE + ": " + e.getMessage(), e);
        } finally {
            if (own && conn != null) {
                try {
                    conn.close();
                } catch (SQLException e) {
                    // ignore
                }
            }
        }
    }
}
