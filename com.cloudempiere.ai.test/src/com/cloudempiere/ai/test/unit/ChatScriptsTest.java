package com.cloudempiere.ai.test.unit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.component.ChatScripts;
import com.cloudempiere.ai.test.categories.UnitTest;

/** The chat's copy buttons put a chat text into an onclick attribute or a script block (CLD-3167). */
@UnitTest
class ChatScriptsTest {

    @Test
    void aQuoteInTheTextCannotEndTheOnclickAttribute() {
        String literal = ChatScripts.jsString("Expected: \"Saved: <number>\", and Open');alert(1);//");
        assertThat(literal).doesNotContain("\"", "<", ">", "&");
        assertThat(literal.substring(1, literal.length() - 1)).doesNotContain("'");
    }

    @Test
    void theTextCannotEndTheScriptBlock() {
        assertThat(ChatScripts.jsString("a</SCRIPT ><img src=x onerror=alert(1)>")).doesNotContain("<", ">");
    }

    @Test
    void theLiteralKeepsTheText() {
        assertThat(ChatScripts.jsString("a\"b'c<d>&e\\f\ng"))
            .isEqualTo("'a\\u0022b\\u0027c\\u003cd\\u003e\\u0026e\\\\f\\ng'");
        assertThat(ChatScripts.jsString(null)).isEqualTo("''");
    }
}
