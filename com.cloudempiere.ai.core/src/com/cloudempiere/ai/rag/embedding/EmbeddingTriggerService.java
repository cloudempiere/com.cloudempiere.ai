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

import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Properties;
import java.util.logging.Level;

import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;

/**
 * Service for trigger-based embedding operations.
 *
 * <p>Provides operations for adding, updating, and deleting embeddings
 * in response to iDempiere PO events. This service is called by event handlers
 * when K_Entry or other embeddable entities change.
 *
 * <p>Key features:
 * <ul>
 *   <li>Synchronous embedding on entity change (not async queue)</li>
 *   <li>Same text and organization as the stored row: not embedded again</li>
 *   <li>Tenant and organization of the record, not of the login (CLD-3136)</li>
 *   <li>One row per record, replaced in place ({@link AIGEmbeddingStore#addBySource}); the old row is removed only
 *       after the new one is stored</li>
 *   <li>Writes on its own connection, outside the save transaction</li>
 *   <li>Source tracking (source_type, source_id, source_table)</li>
 * </ul>
 *
 * <p>Reference: ADR-029 (Push to Vector on K_Entry Change pattern)
 *
 * @author Cloudempiere AI Team
 * @version ADR-029
 * @since v0.12.0
 */
@Component(
    service = IEmbeddingTriggerService.class,
    immediate = true,
    property = {
        "service.ranking:Integer=100"
    }
)
public class EmbeddingTriggerService implements IEmbeddingTriggerService {

    private static final CLogger log = CLogger.getCLogger(EmbeddingTriggerService.class);

    /** Source type for knowledge entries */
    public static final String SOURCE_TYPE_KNOWLEDGE_ENTRY = "knowledge_entry";

    @Reference
    private IEmbeddingStoreProvider storeProvider;

    @Activate
    public void activate() {
        long startTime = System.currentTimeMillis();
        log.warning("[STARTUP TIMING] EmbeddingTriggerService.activate() START");

        log.info("EmbeddingTriggerService activated");

        long elapsed = System.currentTimeMillis() - startTime;
        log.warning("[STARTUP TIMING] EmbeddingTriggerService.activate() COMPLETED in " + elapsed + "ms");
    }

    @Deactivate
    public void deactivate() {
        log.info("EmbeddingTriggerService deactivated");
    }

    @Override
    public EmbeddingResult addOrUpdateEmbedding(Properties ctx, int clientId, int orgId, String sourceType,
            String sourceId, String sourceTable, String textContent, String title, String language) {

        long startTime = System.currentTimeMillis();

        if (!isAvailable()) {
            return EmbeddingResult.failed("Embedding service not available");
        }

        if (textContent == null || textContent.trim().isEmpty()) {
            return EmbeddingResult.skipped("Empty content - nothing to embed");
        }

        try {
            int userId = Env.getAD_User_ID(ctx);
            // every row carries its language: the search prefers the user's (CLD-3132)
            if (language == null || language.isEmpty()) {
                language = AIGEmbeddingStore.tenantLanguage(ctx, clientId);
            }

            // Calculate content hash for deduplication
            String contentHash = calculateHash(textContent);

            // Same text and same organization: nothing to do (a move to another organization must reach the row,
            // the search filters on it)
            String existingId = findBySourceAndHash(sourceType, sourceId, clientId, orgId, language, contentHash);
            if (existingId != null) {
                log.fine("Embedding unchanged (hash match) for " + sourceType + "/" + sourceId);
                return EmbeddingResult.skipped("Content unchanged");
            }

            // Get embedding model
            UsageCountingEmbeddingModel model = getEmbeddingModel(ctx);
            if (model == null) {
                return EmbeddingResult.failed("Embedding model not available");
            }

            // Build metadata
            Metadata metadata = Metadata.from("source_type", sourceType)
                .put("source_id", sourceId)
                .put("source_table", sourceTable)
                .put("ad_client_id", String.valueOf(clientId))
                .put("ad_org_id", String.valueOf(orgId))
                .put("createdby", String.valueOf(userId));

            if (title != null && !title.isEmpty()) {
                metadata.put("title", title);
            }
            if (language != null && !language.isEmpty()) {
                metadata.put("ad_language", language);
            }

            // Create segment and generate embedding
            TextSegment segment = TextSegment.from(textContent, metadata);
            Embedding embedding = model.embed(segment).content();
            model.record(ctx, "rag-embed:" + sourceType);

            // Store embedding
            EmbeddingStore<TextSegment> store = storeProvider.getStore();
            String embeddingId = AIGEmbeddingStore.addBySource(store, embedding, segment);

            // Rows of this record under another id (written before CLD-3136 with random ids, or before CLD-3132
            // without a language), in this language only: only after the new row is stored, so a provider failure
            // never leaves the record without a row
            int deleted = deleteBySource(sourceType, sourceId, clientId, embeddingId, language);
            if (deleted > 0) {
                log.fine("Deleted " + deleted + " older embedding(s) for " + sourceType + "/" + sourceId);
            }

            long duration = System.currentTimeMillis() - startTime;
            log.info("Added embedding for " + sourceType + "/" + sourceId +
                    " [" + duration + "ms, " + textContent.length() + " chars]");

            return EmbeddingResult.success(embeddingId, "stored", duration);

        } catch (Exception e) {
            log.log(Level.SEVERE, "Failed to add embedding for " + sourceType + "/" + sourceId, e);
            return EmbeddingResult.failed("Embedding failed: " + e.getMessage());
        }
    }

    @Override
    public int deleteEmbedding(Properties ctx, int clientId, String sourceType, String sourceId) {
        if (!isAvailable()) {
            log.warning("Cannot delete embedding - service not available");
            return 0;
        }

        int deleted = deleteBySource(sourceType, sourceId, clientId, null, null);

        if (deleted > 0) {
            log.info("Deleted " + deleted + " embedding(s) for " + sourceType + "/" + sourceId);
        }

        return deleted;
    }

    @Override
    public boolean hasEmbedding(Properties ctx, String sourceType, String sourceId) {
        if (!storeProvider.isAvailable()) {
            return false;
        }

        int clientId = Env.getAD_Client_ID(ctx);
        String sql = "SELECT 1 FROM " + storeProvider.getTableName() +
                    " WHERE SourceType = ? AND SourceID = ? AND AD_Client_ID = ? LIMIT 1";

        PreparedStatement pstmt = null;
        ResultSet rs = null;
        try {
            pstmt = DB.prepareStatement(sql, null);
            pstmt.setString(1, sourceType);
            pstmt.setString(2, sourceId);
            pstmt.setInt(3, clientId);
            rs = pstmt.executeQuery();
            return rs.next();
        } catch (SQLException e) {
            log.log(Level.WARNING, "Failed to check embedding existence", e);
            return false;
        } finally {
            DB.close(rs, pstmt);
        }
    }

    @Override
    public boolean isAvailable() {
        return storeProvider != null && storeProvider.isAvailable();
    }

    /**
     * Calculate SHA-256 hash of content for deduplication.
     */
    private String calculateHash(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content.getBytes("UTF-8"));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (Exception e) {
            log.log(Level.WARNING, "Hash calculation failed", e);
            return null;
        }
    }

    /** The row of the record with this text and organization, or null: then the save must embed. */
    private String findBySourceAndHash(String sourceType, String sourceId, int clientId, int orgId, String language,
            String contentHash) {
        if (contentHash == null) return null;

        String sql = "SELECT AIG_Embedding_UU FROM " + storeProvider.getTableName() +
                    " WHERE SourceType = ? AND SourceID = ? AND AD_Client_ID = ? AND AD_Org_ID = ? AND AD_Language = ?"
                    + " AND TextSegmentHash = ?";

        PreparedStatement pstmt = null;
        ResultSet rs = null;
        try {
            pstmt = DB.prepareStatement(sql, null);
            pstmt.setString(1, sourceType);
            pstmt.setString(2, sourceId);
            pstmt.setInt(3, clientId);
            pstmt.setInt(4, orgId);
            pstmt.setString(5, language);
            pstmt.setString(6, contentHash);
            rs = pstmt.executeQuery();
            if (rs.next()) {
                return rs.getString(1);
            }
        } catch (SQLException e) {
            log.log(Level.FINE, "Failed to find embedding by hash", e);
        } finally {
            DB.close(rs, pstmt);
        }
        return null;
    }

    /**
     * Deletes the rows of a record, every language; with {@code keepId}, all but that row of {@code language} and the
     * rows without a language, so the record's rows in other languages stay.
     */
    private int deleteBySource(String sourceType, String sourceId, int clientId, String keepId, String language) {
        String sql = "DELETE FROM " + storeProvider.getTableName() +
                    " WHERE SourceType = ? AND SourceID = ? AND AD_Client_ID = ?"
                    + (keepId == null ? "" : " AND AIG_Embedding_UU::text <> ? AND (AD_Language = ? OR AD_Language IS NULL)");

        try {
            Object[] params = keepId == null ? new Object[] { sourceType, sourceId, clientId }
                : new Object[] { sourceType, sourceId, clientId, keepId, language };
            return DB.executeUpdate(sql, params, false, null);
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to delete embeddings", e);
            return 0;
        }
    }

    /** The RAG embedding model (System provider, ADR-066) with a fresh usage counter; the factory caches the client */
    private UsageCountingEmbeddingModel getEmbeddingModel(Properties ctx) {
        return UsageCountingEmbeddingModel.forRag(ctx);
    }
}
