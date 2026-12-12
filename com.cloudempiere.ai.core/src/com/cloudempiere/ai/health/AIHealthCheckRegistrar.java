package com.cloudempiere.ai.health;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.logging.Level;

import org.compiere.Adempiere;
import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

import com.cloudempiere.ai.rag.embedding.AIGEmbeddingStore;
import com.cloudempiere.ai.rag.embedding.UsageCountingEmbeddingModel;
import com.cloudempiere.core.health.CheckResult;
import com.cloudempiere.core.health.IHealthService;
import com.cloudempiere.core.health.IPrerequisiteCheck;
import com.cloudempiere.core.health.PrerequisiteTier;

/**
 * Registers AI-specific health checks with the core health service.
 *
 * <p>This component has an OPTIONAL reference to IHealthService from
 * com.cloudempiere.core.base. When available, it:
 * <ul>
 *   <li>Registers AI-specific health checks</li>
 *   <li>Notifies AIPluginHealthService to delegate to core</li>
 * </ul>
 *
 * <p>When core is not available, AIPluginHealthService operates standalone.
 *
 * @author Cloudempiere
 */
@Component(immediate = true)
public class AIHealthCheckRegistrar {

	private static final CLogger log = CLogger.getCLogger(AIHealthCheckRegistrar.class);

	/** Check names; the chat's availability depends on these two (AIPluginHealthService.CHAT_CHECK_NAMES) */
	static final String CHECK_PROVIDER_TABLE = "AI Provider Table";
	static final String CHECK_ACTIVE_PROVIDER = "Active AI Provider";

	private volatile IHealthService healthService;
	private volatile boolean registered = false;

	@Reference(
		cardinality = ReferenceCardinality.OPTIONAL,
		policy = ReferencePolicy.DYNAMIC,
		unbind = "unbindHealthService"
	)
	public void bindHealthService(IHealthService service) {
		this.healthService = service;
		log.info("Core IHealthService bound - registering AI health checks");

		// Notify AIPluginHealthService to delegate
		AIPluginHealthService.setCoreHealthService(service);

		registerAIChecks();
	}

	public void unbindHealthService(IHealthService service) {
		if (this.healthService == service) {
			log.info("Core IHealthService unbound");
			unregisterAIChecks();
			AIPluginHealthService.setCoreHealthService(null);
			this.healthService = null;
		}
	}

	@Activate
	public void activate() {
		log.fine("AIHealthCheckRegistrar activated");
	}

	@Deactivate
	public void deactivate() {
		log.fine("AIHealthCheckRegistrar deactivated");
		unregisterAIChecks();
	}

	private void registerAIChecks() {
		if (healthService == null || registered) {
			return;
		}

		try {
			// Register AI-specific checks
			healthService.registerCheck(new AIProviderTableCheck());
			healthService.registerCheck(new AIActiveProviderCheck());
			healthService.registerCheck(new AIPgVectorCheck());

			// Register AI features
			healthService.registerFeature("rag", "pgvector Extension");
			healthService.registerFeature(AIUIService.FEATURE_CHAT, CHECK_ACTIVE_PROVIDER);

			registered = true;
			log.info("Registered AI health checks with core service");

		} catch (Exception e) {
			log.log(Level.WARNING, "Failed to register AI health checks", e);
		}
	}

	private void unregisterAIChecks() {
		if (healthService == null || !registered) {
			return;
		}

		try {
			healthService.unregisterCheck("ai.table.AIG_Provider");
			healthService.unregisterCheck("ai.provider.active");
			healthService.unregisterCheck("ai.extension.pgvector");
			registered = false;
		} catch (Exception e) {
			log.log(Level.FINE, "Error unregistering AI checks", e);
		}
	}

	// =========================================================================
	// AI-specific health checks
	// =========================================================================

	private static class AIProviderTableCheck implements IPrerequisiteCheck {
		@Override
		public String getCheckId() {
			return "ai.table.AIG_Provider";
		}

		@Override
		public String getCheckName() {
			return CHECK_PROVIDER_TABLE;
		}

		@Override
		public PrerequisiteTier getTier() {
			return PrerequisiteTier.CRITICAL;
		}

		@Override
		public String getDescription() {
			return "Verify AIG_Provider table exists for AI provider configuration";
		}

		@Override
		public CheckResult execute() {
			if (!Adempiere.isStarted()) {
				return CheckResult.unavailable(getCheckName(), getTier(), "Database not available");
			}

			String sql = "SELECT 1 FROM AIG_Provider WHERE 1=0";
			try (PreparedStatement pstmt = DB.prepareStatement(sql, null)) {
				pstmt.executeQuery();
				return CheckResult.passed(getCheckName(), getTier());
			} catch (Exception e) {
				return CheckResult.failed(getCheckName(), getTier(),
						"AIG_Provider table not found",
						"Deploy AI plugin 2Pack or run migration scripts");
			}
		}
	}

	private static class AIActiveProviderCheck implements IPrerequisiteCheck {
		@Override
		public String getCheckId() {
			return "ai.provider.active";
		}

		@Override
		public String getCheckName() {
			return CHECK_ACTIVE_PROVIDER;
		}

		@Override
		public PrerequisiteTier getTier() {
			return PrerequisiteTier.REQUIRED;
		}

		@Override
		public String getDescription() {
			return "Verify at least one AI provider is configured and active";
		}

		@Override
		public CheckResult execute() {
			if (!Adempiere.isStarted()) {
				return CheckResult.unavailable(getCheckName(), getTier(), "Database not available");
			}

			// First check if table exists
			String tableCheck = "SELECT 1 FROM AIG_Provider WHERE 1=0";
			try (PreparedStatement pstmt = DB.prepareStatement(tableCheck, null)) {
				pstmt.executeQuery();
			} catch (Exception e) {
				return CheckResult.skipped(getCheckName(), getTier(), "AIG_Provider table not available");
			}

			// Check for active provider
			String sql = "SELECT COUNT(*) FROM AIG_Provider WHERE IsActive = 'Y'";
			try (PreparedStatement pstmt = DB.prepareStatement(sql, null);
				 ResultSet rs = pstmt.executeQuery()) {
				if (rs.next() && rs.getInt(1) > 0) {
					return CheckResult.passed(getCheckName(), getTier(),
							rs.getInt(1) + " active provider(s) configured");
				}
				return CheckResult.failed(getCheckName(), getTier(),
						"No active AI providers configured",
						"Configure at least one AI provider in the AIG_Provider window");
			} catch (Exception e) {
				return CheckResult.failed(getCheckName(), getTier(),
						"Error checking providers: " + e.getMessage(), e);
			}
		}
	}

	/**
	 * pgvector installed, AIG_Embedding.Embedding of the RAG dimension and an embedding model of the same size: what
	 * RAG needs (CLD-3136). Shared by this registrar and {@link AIPluginHealthService}, so both report the same.
	 */
	static CheckResult checkPgVector(String name, PrerequisiteTier tier) {
		if (!Adempiere.isStarted()) {
			return CheckResult.unavailable(name, tier, "Database not available");
		}

		String sql = "SELECT extversion FROM pg_extension WHERE extname = 'vector'";
		try (PreparedStatement pstmt = DB.prepareStatement(sql, null);
			 ResultSet rs = pstmt.executeQuery()) {
			if (rs.next()) {
				String version = rs.getString(1);
				// the column the RAG store needs (CLD-3136); without it RAG is off
				String expected = "vector(" + AIGEmbeddingStore.DEFAULT_DIMENSION + ")";
				String type = DB.getSQLValueString(null, "SELECT format_type(atttypid, atttypmod) FROM pg_attribute"
					+ " WHERE attrelid = to_regclass('aig_embedding') AND attname = 'embedding'");
				if (!expected.equals(type)) {
					return CheckResult.failed(name, tier,
							"AIG_Embedding.Embedding is " + (type == null ? "missing" : type) + ", expected "
							+ expected + " - RAG features disabled",
							"Run migration 202612120100_CLD-3136.sql, then the RAG ingestion");
				}
				// the System provider's embedding model must return the same size, else every search fails
				String modelProblem = checkEmbeddingDimension();
				if (modelProblem != null) {
					return CheckResult.failed(name, tier, modelProblem + " - RAG features disabled",
							"Use Bedrock Titan v2 or AI Hub text-embedding-3-small on the System default AI provider (ADR-066)");
				}
				return CheckResult.passed(name, tier,
						"pgvector " + version + " installed, AIG_Embedding.Embedding " + expected);
			}
			return CheckResult.failed(name, tier,
					"pgvector extension not installed - RAG features disabled",
					"Run: CREATE EXTENSION IF NOT EXISTS vector;");
		} catch (Exception e) {
			if (e.getMessage() != null && e.getMessage().contains("pg_extension")) {
				return CheckResult.skipped(name, tier,
						"Not a PostgreSQL database - pgvector not applicable");
			}
			return CheckResult.failed(name, tier,
					"Error checking pgvector: " + e.getMessage(), e);
		}
	}

	/**
	 * The RAG embedding model's dimension against the column's; null when they match. The model reports its dimension
	 * once (one short embedding call), the factory keeps the client.
	 */
	private static String checkEmbeddingDimension() {
		try {
			UsageCountingEmbeddingModel model = UsageCountingEmbeddingModel.forRag(Env.getCtx());
			if (model == null) {
				return "No System default AI provider with an embedding model";
			}
			int dimension = model.dimension();
			return dimension == AIGEmbeddingStore.DEFAULT_DIMENSION ? null
				: "The embedding model returns " + dimension + " dimensions, AIG_Embedding holds "
					+ AIGEmbeddingStore.DEFAULT_DIMENSION;
		} catch (Exception e) {
			return "The embedding model could not be checked: " + e.getMessage();
		}
	}

	private static class AIPgVectorCheck implements IPrerequisiteCheck {
		@Override
		public String getCheckId() {
			return "ai.extension.pgvector";
		}

		@Override
		public String getCheckName() {
			return "pgvector Extension";
		}

		@Override
		public PrerequisiteTier getTier() {
			return PrerequisiteTier.OPTIONAL;
		}

		@Override
		public String getDescription() {
			return "Verify pgvector is installed and AIG_Embedding.Embedding is vector("
				+ AIGEmbeddingStore.DEFAULT_DIMENSION + "), so RAG can store and search embeddings";
		}

		@Override
		public CheckResult execute() {
			return checkPgVector(getCheckName(), getTier());
		}
	}
}
