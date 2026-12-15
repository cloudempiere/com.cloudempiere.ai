package com.cloudempiere.ai.test.unit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.provider.langchain4j.tools.ToolLabels;
import com.cloudempiere.ai.test.categories.UnitTest;

/** The tool timeline says what each step works on (CLD-3167). */
@UnitTest
class ToolLabelsTest {

    @Test
    void aCommandIsNamedByItsDescriptionAndShowsTheCustomer() {
        ToolLabels.register("request_create", "Create a request (a complaint, question or task) for a customer. More.");
        String detail = ToolLabels.detail("{\"customer\":\"C&W Construction\",\"order\":\"80024\",\"summary\":\"x\"}", null);
        assertThat(ToolLabels.describe(ToolLabels.label("request_create"), detail))
            .isEqualTo("Create a request: C&W Construction, 80024");
    }

    @Test
    void aReadShowsTheTableAndTheValuesLookedFor() {
        String detail = ToolLabels.detail("{\"tableName\":\"C_BPartner\",\"filters\":[{\"column\":\"Name\","
                + "\"op\":\"like\",\"value\":\"%Construction%\"}]}", t -> "Business Partner");
        assertThat(ToolLabels.describe("Searching records...", detail))
            .isEqualTo("Searching records: Business Partner, Construction");
    }

    @Test
    void withoutReadableArgumentsTheLabelStandsAlone() {
        assertThat(ToolLabels.describe("Looking up order...", ToolLabels.detail("not json", null)))
            .isEqualTo("Looking up order");
        assertThat(ToolLabels.label("someUnknown_tool")).isEqualTo("Some unknown tool");
    }

    @Test
    void aLongDetailIsCut() {
        String detail = ToolLabels.detail("{\"name\":\"" + "x".repeat(200) + "\"}", null);
        assertThat(detail).hasSize(80).endsWith("…");
    }
}
