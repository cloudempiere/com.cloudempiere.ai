package com.cloudempiere.ai.provider.langchain4j.tools;

/**
 * A file a tool produced during its call (for example a PDF). Added with {@link ToolResultFiles#add}; MCP embeds
 * it as a resource in the tools/call result (CLD-2549).
 *
 * @param name     file name, shown to the client
 * @param mimeType MIME type, for example {@code application/pdf}
 * @param content  the bytes
 */
public record ToolFile(String name, String mimeType, byte[] content) {
}
