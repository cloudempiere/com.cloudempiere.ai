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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.settings.AIDefaults;
import com.cloudempiere.ai.settings.ProviderSettings;
import com.cloudempiere.ai.test.categories.UnitTest;

/**
 * CLD-3146 (ADR-069): the model settings of a provider (AD_Dataset ai.provider), the AI settings (ai.settings), and the
 * schemas that describe them.
 */
@UnitTest
public class ProviderSettingsTest {

    static final Path SCHEMA = Paths.get("com.cloudempiere.ai.core", "schema", "provider-settings.v1.schema.json");
    static final Path SETTINGS_SCHEMA = Paths.get("com.cloudempiere.ai.core", "schema", "settings.v1.schema.json");
    static final String SCRIPT = "202612121600_CLD-3146.sql";
    /** The provider schema changed in CLD-3145; this script writes it */
    static final String PROVIDER_SCRIPT = "202612131800_CLD-3145.sql";
    /** The AI settings schema changed in CLD-3193 (invoiceMatchRanking); this script writes it, PostgreSQL only (ADR-073) */
    static final String SETTINGS_SCRIPT = "202612161800_CLD-3193.sql";

    static Path repoFile(Path rel) {
        return Files.exists(rel) ? rel : Paths.get("..").resolve(rel);
    }

    @Test
    void emptyMeansDefaults() {
        for (String json : new String[] { null, "", "  ", "{}" }) {
            ProviderSettings s = ProviderSettings.parse(json, "test");
            assertThat(s.thinking()).isEqualTo(ProviderSettings.THINKING_OFF);
            assertThat(s.thinks()).isFalse();
            assertThat(s.thinkingBudget()).isZero();
            assertThat(s.answerMaxTokens()).isEqualTo(AIDefaults.MAX_TOKENS);
            assertThat(s.outputMaxTokens()).isEqualTo(AIDefaults.MAX_TOKENS);
            assertThat(s.temperature()).as("not set: not sent").isNull();
            assertThat(s.messagesTemperature()).isNull();
            assertThat(s.outputEffort()).isNull();
            assertThat(s.embeddingModel()).as("no built-in embedding model").isNull();
            assertThat(s.timeoutOrDefault()).isEqualTo(AIDefaults.TIMEOUT_SECONDS);
            assertThat(s.logRequests()).isFalse();
            assertThat(s.region()).isNull();
        }
    }

    @Test
    void readsEveryKey() {
        ProviderSettings s = ProviderSettings.parse("{\"thinking\":\"on\",\"effort\":\"high\",\"maxTokens\":8000,"
            + "\"temperature\":0.2,\"region\":\"eu-central-1\",\"timeoutSeconds\":120,"
            + "\"embeddingModel\":\"amazon.titan-embed-text-v2:0\",\"logRequests\":true}", "test");
        assertThat(s.thinking()).isEqualTo(ProviderSettings.THINKING_ON);
        assertThat(s.effort()).isEqualTo("high");
        assertThat(s.answerMaxTokens()).isEqualTo(8000);
        assertThat(s.temperature()).isEqualTo(0.2);
        assertThat(s.region()).isEqualTo("eu-central-1");
        assertThat(s.timeoutOrDefault()).isEqualTo(120);
        assertThat(s.embeddingModel()).isEqualTo("amazon.titan-embed-text-v2:0");
        assertThat(s.logRequests()).isTrue();
    }

    @Test
    void thinkingBudgetFollowsEffort() {
        assertThat(ProviderSettings.parse("{\"thinking\":\"on\"}", "t").thinkingBudget()).isEqualTo(AIDefaults.THINKING_BUDGET);
        assertThat(ProviderSettings.parse("{\"thinking\":\"on\",\"effort\":\"low\"}", "t").thinkingBudget()).isEqualTo(2048);
        assertThat(ProviderSettings.parse("{\"thinking\":\"on\",\"effort\":\"max\"}", "t").thinkingBudget()).isEqualTo(32768);
        assertThat(ProviderSettings.parse("{\"thinking\":\"off\",\"effort\":\"max\"}", "t").thinkingBudget()).isZero();
        assertThat(ProviderSettings.parse("{\"thinking\":\"adaptive\",\"effort\":\"max\"}", "t").thinkingBudget())
            .as("adaptive thinking has no budget").isZero();
    }

    @Test
    void thinkingModes() {
        ProviderSettings off = ProviderSettings.parse("{\"thinking\":\"off\",\"effort\":\"low\",\"temperature\":0.3}", "t");
        assertThat(off.thinks()).isFalse();
        assertThat(off.outputEffort()).as("effort sent as output_config").isEqualTo("low");
        assertThat(off.messagesTemperature()).isEqualTo(0.3);
        assertThat(off.outputMaxTokens()).isEqualTo(AIDefaults.MAX_TOKENS);

        ProviderSettings on = ProviderSettings.parse("{\"thinking\":\"on\",\"effort\":\"high\",\"temperature\":0.3}", "t");
        assertThat(on.budgetThinking()).isTrue();
        assertThat(on.adaptiveThinking()).isFalse();
        assertThat(on.outputEffort()).as("the effort sets the budget, older models reject effort").isNull();
        assertThat(on.messagesTemperature()).as("budget thinking accepts only 1").isEqualTo(AIDefaults.THINKING_TEMPERATURE);
        assertThat(on.outputMaxTokens()).isEqualTo(AIDefaults.MAX_TOKENS + 8192);

        ProviderSettings adaptive = ProviderSettings.parse("{\"thinking\":\"adaptive\",\"effort\":\"xhigh\"}", "t");
        assertThat(adaptive.adaptiveThinking()).isTrue();
        assertThat(adaptive.budgetThinking()).isFalse();
        assertThat(adaptive.outputEffort()).isEqualTo("xhigh");
        assertThat(adaptive.messagesTemperature()).as("not set: not sent").isNull();
        assertThat(adaptive.thinkingTokens()).as("headroom for the thinking").isEqualTo(16384);
        assertThat(adaptive.outputMaxTokens()).isEqualTo(AIDefaults.MAX_TOKENS + 16384);
        assertThat(ProviderSettings.parse("{\"thinking\":\"adaptive\"}", "t").thinkingTokens())
            .isEqualTo(AIDefaults.THINKING_BUDGET);
    }

    @Test
    void anUnknownThinkingModeIsOff() {
        assertThat(ProviderSettings.parse("{\"thinking\":\"yes\"}", "t").thinking()).isEqualTo(ProviderSettings.THINKING_OFF);
        assertThat(ProviderSettings.parse("{\"thinking\":true}", "t").thinks()).isFalse();
    }

    @Test
    void withoutThinkingKeepsEveryOtherSetting() {
        ProviderSettings s = ProviderSettings.parse("{\"thinking\":\"adaptive\",\"effort\":\"high\",\"maxTokens\":2000,"
            + "\"temperature\":0.4,\"region\":\"eu-central-1\",\"timeoutSeconds\":60,\"embeddingModel\":\"e\",\"logRequests\":true}", "t");
        assertThat(s.withoutThinking()).isEqualTo(new ProviderSettings(ProviderSettings.THINKING_OFF, "high", 2000, 0.4,
            "eu-central-1", 60, "e", true));
    }

    @Test
    void wrongValuesAreSkippedNotFatal() {
        ProviderSettings s = ProviderSettings.parse("{\"maxTokens\":\"many\",\"logRequests\":\"yes\",\"unknown\":1,"
            + "\"timeoutSeconds\":1.5}", "test");
        assertThat(s.answerMaxTokens()).isEqualTo(AIDefaults.MAX_TOKENS);
        assertThat(s.logRequests()).isFalse();
        assertThat(s.timeoutOrDefault()).isEqualTo(AIDefaults.TIMEOUT_SECONDS);
        assertThat(ProviderSettings.parse("not json", "test")).isEqualTo(ProviderSettings.DEFAULTS);
    }

    @Test
    void thePluginHoldsNoModelNames() throws Exception {
        // ADR-070: models are data (Model Name, embeddingModel, AIG_ModelPricing), never constants
        for (java.lang.reflect.Field f : AIDefaults.class.getDeclaredFields()) {
            assertThat(f.getName()).as("AIDefaults." + f.getName()).doesNotContain("MODEL");
            if (f.getType() == String.class && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                assertThat((String) f.get(null)).as("AIDefaults." + f.getName())
                    .doesNotContainIgnoringCase("claude").doesNotContainIgnoringCase("llama")
                    .doesNotContainIgnoringCase("titan").doesNotContainIgnoringCase("gpt");
            }
        }
    }

    @Test
    void schemaListsExactlyTheKeysTheReaderKnows() throws Exception {
        JSONObject schema = new JSONObject(Files.readString(repoFile(SCHEMA), StandardCharsets.UTF_8));
        assertThat(schema.getString("$id")).isEqualTo(ProviderSettings.SCHEMA_URI);
        assertThat(schema.getBoolean("additionalProperties")).isFalse();
        assertThat(schema.getJSONObject("properties").keySet()).containsExactlyInAnyOrderElementsOf(ProviderSettings.KEYS);
    }

    @Test
    void providerSchemaDefaultsAreTheBuiltInDefaults() throws Exception {
        JSONObject p = new JSONObject(Files.readString(repoFile(SCHEMA), StandardCharsets.UTF_8)).getJSONObject("properties");
        assertThat(p.getJSONObject("thinking").getString("default")).isEqualTo(ProviderSettings.THINKING_OFF);
        java.util.List<String> modes = new java.util.ArrayList<>();
        p.getJSONObject("thinking").getJSONArray("oneOf").forEach(o -> modes.add(((JSONObject) o).getString("const")));
        assertThat(modes).containsExactlyInAnyOrder(ProviderSettings.THINKING_OFF, ProviderSettings.THINKING_ON,
            ProviderSettings.THINKING_ADAPTIVE);
        assertThat(p.getJSONObject("maxTokens").getInt("default")).isEqualTo(AIDefaults.MAX_TOKENS);
        assertThat(p.getJSONObject("temperature").has("default")).as("not set: not sent").isFalse();
        assertThat(p.getJSONObject("embeddingModel").has("default")).as("no built-in model").isFalse();
        assertThat(p.getJSONObject("timeoutSeconds").getInt("default")).isEqualTo(AIDefaults.TIMEOUT_SECONDS);
        assertThat(p.getJSONObject("logRequests").getBoolean("default")).isFalse();
        java.util.List<String> efforts = new java.util.ArrayList<>();
        p.getJSONObject("effort").getJSONArray("oneOf").forEach(o -> efforts.add(((JSONObject) o).getString("const")));
        assertThat(efforts).containsExactlyInAnyOrderElementsOf(AIDefaults.THINKING_BUDGET_BY_EFFORT.keySet());
    }

    @Test
    void settingsSchemaDefaultsAreTheBuiltInDefaults() throws Exception {
        JSONObject schema = new JSONObject(Files.readString(repoFile(SETTINGS_SCHEMA), StandardCharsets.UTF_8));
        assertThat(schema.getString("$id")).isEqualTo("https://schemas.cloudempiere.com/ai/settings/1.0.0");
        assertThat(schema.getBoolean("additionalProperties")).isFalse();
        assertThat(schema.getJSONArray("x-anchors").toList()).containsExactly("AD_Role", "AD_Org", "AD_Client");
        JSONObject p = schema.getJSONObject("properties");
        assertThat(p.getJSONObject("queryDatabaseEnabled").getBoolean("default")).isEqualTo(AIDefaults.QUERY_DATABASE_ENABLED);
        assertThat(p.getJSONObject("queryMaxRows").getInt("default")).isEqualTo(AIDefaults.QUERY_MAX_ROWS);
        assertThat(p.getJSONObject("queryTimeoutSeconds").getInt("default")).isEqualTo(AIDefaults.QUERY_TIMEOUT_SECONDS);
        assertThat(p.getJSONObject("queryMaxFailures").getInt("default")).isEqualTo(AIDefaults.QUERY_MAX_FAILURES);
        assertThat(p.getJSONObject("readTableDefaultRows").getInt("default")).isEqualTo(AIDefaults.READTABLE_DEFAULT_ROWS);
        assertThat(p.getJSONObject("readTableMaxRows").getInt("default")).isEqualTo(AIDefaults.READTABLE_MAX_ROWS);
        assertThat(p.getJSONObject("ragMinScore").getDouble("default")).isEqualTo(AIDefaults.RAG_MIN_SCORE);
        assertThat(p.getJSONObject("ragMaxResults").getInt("default")).isEqualTo(AIDefaults.RAG_MAX_RESULTS);
        assertThat(p.getJSONObject("chatMemoryMessages").getInt("default")).isEqualTo(AIDefaults.CHAT_MEMORY_MESSAGES);
        assertThat(p.getJSONObject("chatStreaming").getBoolean("default")).isEqualTo(AIDefaults.CHAT_STREAMING);
        assertThat(p.getJSONObject("mcpServerEnabled").getBoolean("default")).isEqualTo(AIDefaults.MCP_SERVER_ENABLED);
        assertThat(p.getJSONObject("invoiceMatchRanking").getBoolean("default")).isEqualTo(AIDefaults.INVOICE_MATCH_RANKING);
        assertThat(p.getJSONObject("mcpMaxRequestBytes").getInt("default")).isEqualTo(AIDefaults.MCP_MAX_REQUEST_BYTES);
        assertThat(p.getJSONObject("mcpMaxEmbeddedKb").getInt("default")).isEqualTo(AIDefaults.MCP_MAX_EMBEDDED_KB);
        for (String key : p.keySet()) {
            assertThat(p.getJSONObject(key).has("x-label")).as(key + " has a label").isTrue();
        }
    }

    @Test
    void migrationsHoldTheSchemaFiles() throws Exception {
        for (Path file : new Path[] { SCHEMA, SETTINGS_SCHEMA }) {
            JSONObject schema = new JSONObject(Files.readString(repoFile(file), StandardCharsets.UTF_8));
            String id = schema.getString("$id");
            String script = file == SCHEMA ? PROVIDER_SCRIPT : SETTINGS_SCRIPT;
            for (String db : file == SCHEMA ? new String[] { "postgresql", "oracle" } : new String[] { "postgresql" }) {
                // Oracle splits the literal into TO_CLOB parts of at most 4000 characters
                String sql = Files.readString(repoFile(Paths.get("migration", db, script)), StandardCharsets.UTF_8)
                    .replace("')\n  || TO_CLOB('", "");
                Matcher m = Pattern.compile("'(\\{\"\\$schema\":\"[^\"]*\",\"\\$id\":\"" + Pattern.quote(id) + "\".*?\\})'(?:\\s*AS JSONB\\))?",
                    Pattern.DOTALL).matcher(sql);
                assertThat(m.find()).as(db + ": literal of " + id).isTrue();
                assertThat(new JSONObject(m.group(1).replace("''", "'")).similar(schema)).as(db + ": " + id + " equals the file")
                    .isTrue();
                assertThat(sql).contains("register_migration_script('" + script + "')");
            }
        }
    }

    @Test
    void bedrockRegionComesFromTheSettingThenTheOldApiKeyThenTheDefault() {
        assertThat(ProviderSettings.bedrockRegion("AKIA:secret:eu-west-1", "eu-central-1")).isEqualTo("eu-central-1");
        assertThat(ProviderSettings.bedrockRegion("AKIA:secret:eu-west-1", null)).isEqualTo("eu-west-1");
        assertThat(ProviderSettings.bedrockRegion("AKIA:secret:eu-west-1", " ")).isEqualTo("eu-west-1");
        assertThat(ProviderSettings.bedrockRegion("AKIA:secret", null)).isEqualTo(AIDefaults.BEDROCK_REGION);
        assertThat(ProviderSettings.bedrockRegion(null, null)).isEqualTo(AIDefaults.BEDROCK_REGION);
    }

}
