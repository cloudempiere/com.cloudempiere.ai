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

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.test.categories.UnitTest;
import com.cloudempiere.ai.util.StreamingMarkdownRenderer;

/**
 * CLD-3137 (ADR-047 phase 3): a table that is still arriving renders as a closed table with a loading row, and
 * HTML inserted after a table (a tool step) does not land inside it.
 */
@UnitTest
public class StreamingTableRenderingTest {

    private static int count(String html, String part) {
        int n = 0;
        for (int i = html.indexOf(part); i >= 0; i = html.indexOf(part, i + part.length())) {
            n++;
        }
        return n;
    }

    private static StreamingMarkdownRenderer streamed(String... chunks) {
        StreamingMarkdownRenderer renderer = new StreamingMarkdownRenderer();
        for (String chunk : chunks) {
            renderer.appendChunk(chunk);
        }
        return renderer;
    }

    @Test
    void halfReceivedTableIsClosedWithLoadingRow() {
        String html = streamed("Orders:\n| Document | Total |\n|---|---|\n| SO-1 | 10 |\n| SO-", "2 | 2")
            .renderCurrentState();

        assertThat(count(html, "<table")).isEqualTo(1);
        assertThat(count(html, "</table>")).isEqualTo(1);
        assertThat(html).contains("ai-table-loading").contains("colspan='2'");
        assertThat(html.indexOf("ai-table-loading")).isLessThan(html.indexOf("</table>"));
        assertThat(html).contains("SO-1");
    }

    @Test
    void headerOnlyTableShowsLoadingRow() {
        String html = streamed("| Product | Qty | Price |\n").renderCurrentState();

        assertThat(html).contains("<th").contains("colspan='3'").endsWith("</table>");
    }

    @Test
    void finishedTableHasNoLoadingRow() {
        StreamingMarkdownRenderer renderer = streamed("| A | B |\n|---|---|\n| 1 | 2 |\n| 3 | 4 |");

        String html = renderer.renderFinal();

        assertThat(html).doesNotContain("ai-table-loading").contains(">3<").contains(">4<");
        assertThat(count(html, "<table")).isEqualTo(1);
        assertThat(count(html, "</table>")).isEqualTo(1);
    }

    @Test
    void streamingRenderDoesNotChangeTheFinalOne() {
        StreamingMarkdownRenderer renderer = streamed("| A |\n|---|\n| 1 |\n");
        renderer.renderCurrentState();
        renderer.renderCurrentState();
        renderer.appendChunk("Done.");

        String html = renderer.renderFinal();

        assertThat(count(html, "</table>")).isEqualTo(1);
        assertThat(html).doesNotContain("ai-table-loading").contains("Done.");
        assertThat(html.indexOf("</table>")).isLessThan(html.indexOf("Done."));
    }

    @Test
    void toolStepAfterTableIsPlacedAfterIt() {
        StreamingMarkdownRenderer renderer = streamed("| A |\n|---|\n| 1 |\n");
        renderer.appendRawHtml("<div id='stream_1_tool_0'>Querying</div>");
        renderer.appendChunk("Next answer");

        String html = renderer.renderFinal();

        assertThat(count(html, "</table>")).isEqualTo(1);
        assertThat(html.indexOf("</table>")).isLessThan(html.indexOf("stream_1_tool_0"));
        assertThat(html).contains("Next answer");
    }

    @Test
    void textWithoutTableIsUnchanged() {
        String html = streamed("Just **bold** text").renderCurrentState();

        assertThat(html).doesNotContain("<table").doesNotContain("ai-table-loading");
    }
}
