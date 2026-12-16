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

import java.util.Locale;

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.test.categories.UnitTest;
import com.cloudempiere.ai.util.AIMessageRenderer;

/** Texts with names from files and invoices show as written and add no markup to the chat (CLD-3178). */
@UnitTest
public class PlainTextAnswerTest {

    private static String shown(String text) {
        return AIMessageRenderer.render(AIMessageRenderer.escape(text), null, null, Locale.ENGLISH);
    }

    @Test
    void aNameKeepsItsCharacters() {
        assertThat(shown("scan_a_b*c*.pdf & Co #1")).contains("scan_a_b*c*.pdf &amp; Co #1").doesNotContain("<em>");
        assertThat(shown("Invoice # 12.xml")).contains("Invoice # 12.xml").doesNotContain("<h1");
    }

    @Test
    void aNameAddsNoLinkAndNoMarkup() {
        assertThat(shown("[pay](javascript:alert(1)).xml")).doesNotContain("<a").contains("[pay](javascript:alert(1)).xml");
        assertThat(shown("<img src=x onerror=alert(1)>.xml")).doesNotContain("<img").contains("&lt;img");
        assertThat(AIMessageRenderer.escape("[[C_BPartner:117|x]]")).doesNotContain("[[");
    }

    @Test
    void theListOfReasonsStaysAList() {
        assertThat(shown("To check:\n- No supplier\n- No tax")).contains("<li>No supplier</li>", "<li>No tax</li>");
    }

    @Test
    void nothingIsNothing() {
        assertThat(AIMessageRenderer.escape(null)).isEmpty();
    }
}
