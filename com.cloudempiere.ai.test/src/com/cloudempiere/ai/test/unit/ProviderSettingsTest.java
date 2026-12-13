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

    static Path repoFile(Path rel) {
        return Files.exists(rel) ? rel : Paths.get("..").resolve(rel);
    }

    @Test
    void emptyMeansDefaults() {
        for (String json : new String[] { null, "", "  ", "{}" }) {
            ProviderSettings s = ProviderSettings.parse(json, "test");
            assertThat(s.thinking()).isFalse();
            assertThat(s.thinkingBudget()).isZero();
            assertThat(s.answerMaxTokens()).isEqualTo(AIDefaults.MAX_TOKENS);
            assertThat(s.temperatureOrDefault()).isEqualTo(AIDefaults.TEMPERATURE);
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
        assertThat(s.thinking()).isTrue();
        assertThat(s.effort()).isEqualTo("high");
        assertThat(s.answerMaxTokens()).isEqualTo(8000);
        assertThat(s.temperatureOrDefault()).isEqualTo(0.2);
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
    void defaultChatModelPerProviderType() {
        assertThat(AIDefaults.chatModel("ANT")).isEqualTo(AIDefaults.ANTHROPIC_MODEL);
        assertThat(AIDefaults.chatModel("ABE")).isEqualTo(AIDefaults.BEDROCK_MODEL);
        assertThat(AIDefaults.chatModel("SAT")).as("the AI Hub needs a Model Name").isEqualTo("unknown");
        assertThat(AIDefaults.chatModel("OLL")).isEqualTo(AIDefaults.LOCAL_MODEL);
        assertThat(AIDefaults.chatModel("XYZ")).isEqualTo("unknown");
        assertThat(AIDefaults.chatModel(null)).isEqualTo("unknown");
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
        assertThat(p.getJSONObject("thinking").getString("default")).isEqualTo("off");
        assertThat(p.getJSONObject("maxTokens").getInt("default")).isEqualTo(AIDefaults.MAX_TOKENS);
        assertThat(p.getJSONObject("temperature").getDouble("default")).isEqualTo(AIDefaults.TEMPERATURE);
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
            for (String db : new String[] { "postgresql", "oracle" }) {
                // Oracle splits the literal into TO_CLOB parts of at most 4000 characters
                String sql = Files.readString(repoFile(Paths.get("migration", db, SCRIPT)), StandardCharsets.UTF_8)
                    .replace("')\n  || TO_CLOB('", "");
                Matcher m = Pattern.compile("'(\\{\"\\$schema\":\"[^\"]*\",\"\\$id\":\"" + Pattern.quote(id) + "\".*?\\})'(?:\\s*AS JSONB\\))?",
                    Pattern.DOTALL).matcher(sql);
                assertThat(m.find()).as(db + ": literal of " + id).isTrue();
                assertThat(new JSONObject(m.group(1).replace("''", "'")).similar(schema)).as(db + ": " + id + " equals the file")
                    .isTrue();
                assertThat(sql).contains("register_migration_script('" + SCRIPT + "')");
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
