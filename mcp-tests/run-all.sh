#!/bin/bash
#
# End-to-end checks of the AI MCP server (McpServlet, POST <server>/ai-mcp) on a running iDempiere.
# Plain curl + jq: each check sends one JSON-RPC request and checks the HTTP status and the reply.
#
# Usage:   ./mcp-tests/run-all.sh
# Needs:   curl, jq; a running server with com.cloudempiere.ai.mcp; a caller whose role has AI access
#          (docs/guides/mcp-server-setup.md, steps 1-3)
#
# Environment:
#   MCP_URL        endpoint, default $IDEMPIERE_URL/ai-mcp
#   MCP_TOKEN      bearer token of the caller (without "Bearer ")
#                  without it the token comes from scripts/idempiere-mcp-token.sh
#                  (IDEMPIERE_URL, IDEMPIERE_CLIENT_ID, IDEMPIERE_PIN, optional IDEMPIERE_USER)
#   MCP_TABLE      a table the caller's role may read, default C_BPartner
#   MCP_INSECURE   1 = accept a self-signed certificate (local server on https://localhost:8443)
#
# Exit code: 0 when every check passes, 1 otherwise. Each request and reply is logged in mcp-tests/results/.

set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RESULTS_DIR="$SCRIPT_DIR/results"
MCP_URL="${MCP_URL:-${IDEMPIERE_URL:-}/ai-mcp}"
MCP_TABLE="${MCP_TABLE:-C_BPartner}"
CURL_OPTS=(-sS --max-time 60)
[ "${MCP_INSECURE:-0}" = "1" ] && CURL_OPTS+=(-k)

for tool in curl jq; do
    command -v "$tool" >/dev/null || { echo "ERROR: $tool is not installed"; exit 1; }
done
if [ "$MCP_URL" = "/ai-mcp" ]; then
    echo "ERROR: set MCP_URL (or IDEMPIERE_URL)"
    exit 1
fi
if [ -z "${MCP_TOKEN:-}" ]; then
    HEADER_JSON=$("$SCRIPT_DIR/../scripts/idempiere-mcp-token.sh") || { echo "ERROR: no token (set MCP_TOKEN)"; exit 1; }
    MCP_TOKEN=$(printf '%s' "$HEADER_JSON" | jq -r '.Authorization' | sed 's/^Bearer //')
fi

mkdir -p "$RESULTS_DIR"
LOG="$RESULTS_DIR/run-$(date +%Y%m%d-%H%M%S).log"
PASSED=0
FAILED=0

# post <body> [token|none|<other token>]: sets STATUS, HEADERS and BODY. The token is never logged.
post() {
    local body="$1" auth="${2:-token}" headers_file out
    headers_file=$(mktemp)
    local args=("${CURL_OPTS[@]}" -D "$headers_file" -o - -w '\n%{http_code}' -X POST "$MCP_URL"
        -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' --data-binary "$body")
    case "$auth" in
        token) args+=(-H "Authorization: Bearer $MCP_TOKEN") ;;
        none) ;;
        *) args+=(-H "Authorization: Bearer $auth") ;;
    esac
    out=$(curl "${args[@]}")
    STATUS="${out##*$'\n'}"
    BODY="${out%$'\n'*}"
    HEADERS=$(tr -d '\r' < "$headers_file")
    rm -f "$headers_file"
    printf '>>> %s\n<<< %s %s\n\n' "$body" "$STATUS" "$BODY" >> "$LOG"
}

# check <name> <exit status of the condition>
check() {
    if [ "$2" = "0" ]; then
        PASSED=$((PASSED + 1))
        printf '  \033[0;32mPASS\033[0m %s\n' "$1"
    else
        FAILED=$((FAILED + 1))
        printf '  \033[0;31mFAIL\033[0m %s (HTTP %s)\n' "$1" "$STATUS"
        printf '%.300s\n' "$BODY" | sed 's/^/       /'
    fi
}

has() { printf '%s' "$BODY" | jq -e "$1" >/dev/null 2>&1; }

# call_tool <id> <name> <arguments json>
call_tool() {
    post "{\"jsonrpc\":\"2.0\",\"id\":$1,\"method\":\"tools/call\",\"params\":{\"name\":\"$2\",\"arguments\":$3}}"
}
tool_text() { printf '%s' "$BODY" | jq -r '.result.content[0].text // empty' 2>/dev/null; }

echo "MCP end-to-end checks against $MCP_URL"
echo "Log: $LOG"

echo "Transport and authentication"
post '{"jsonrpc":"2.0","id":1,"method":"ping"}' none
case "$STATUS" in
    000) echo "ERROR: no server at $MCP_URL"; exit 1 ;;
    404) echo "ERROR: $MCP_URL not found: is com.cloudempiere.ai.mcp installed and active?"; exit 1 ;;
esac
[ "$STATUS" = 401 ] && printf '%s' "$HEADERS" | grep -qi '^WWW-Authenticate: Bearer'
check "no token: 401 with WWW-Authenticate" $?

post '{"jsonrpc":"2.0","id":1,"method":"ping"}' not-a-token
[ "$STATUS" = 401 ]
check "invalid token: 401" $?

STATUS=$(curl "${CURL_OPTS[@]}" -o /dev/null -w '%{http_code}' "$MCP_URL" -H "Authorization: Bearer $MCP_TOKEN")
BODY=""
[ "$STATUS" = 405 ]
check "GET: 405 (no server-sent event stream)" $?

echo "Protocol"
post '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"mcp-tests","version":"1"}}}'
[ "$STATUS" = 200 ] && has '.result.protocolVersion == "2025-06-18" and .result.serverInfo.name == "cloudempiere-ai" and .result.capabilities.tools != null'
check "initialize: version, server name, tools capability" $?

post '{"jsonrpc":"2.0","method":"notifications/initialized"}'
[ "$STATUS" = 202 ] && [ -z "$BODY" ]
check "notification: 202 without body" $?

post '{"jsonrpc":"2.0","id":2,"method":"ping"}'
[ "$STATUS" = 200 ] && has '.id == 2 and .result == {}'
check "ping" $?

post '{"jsonrpc":"2.0","id":3,"method":"resources/list"}'
has '.error.code == -32601'
check "unknown method: -32601" $?

post '{"jsonrpc":"2.0","id":4,'
[ "$STATUS" = 400 ] && has '.error.code == -32700'
check "malformed JSON: 400 with -32700" $?

echo "Tools"
post '{"jsonrpc":"2.0","id":5,"method":"tools/list"}'
[ "$STATUS" = 200 ] && has '[.result.tools[].name] as $n | ($n | index("listTables")) and ($n | index("getTableMetadata")) and ($n | index("queryDatabase")) and ($n | index("readTable"))'
check "tools/list has listTables, getTableMetadata, queryDatabase, readTable" $?
# every tool names its parameters (readTable since CLD-3143, the others since CLD-3132)
has '.result.tools[] | select(.name == "readTable") | .inputSchema.properties | has("tableName") and has("filters")'
check "readTable takes tableName, columns, filters, orderBy, maxRows" $?
has 'all(.result.tools[]; .inputSchema.type == "object")'
check "every tool has an object input schema" $?
has '[.result.tools[].inputSchema.properties // {} | keys[]] | all(test("^arg[0-9]+$") | not)'
check "no tool parameter is called arg0, arg1, ..." $?

# Parameter names come from @P(name = ...) (CLD-3132; before: arg0, arg1, ...)
call_tool 6 listTables "{\"namePattern\":\"$MCP_TABLE\"}"
[ "$STATUS" = 200 ] && has '.result.isError == false' && tool_text | grep -q "$MCP_TABLE"
check "listTables finds $MCP_TABLE" $?

call_tool 7 getTableMetadata "{\"tableName\":\"$MCP_TABLE\"}"
[ "$STATUS" = 200 ] && tool_text | grep -q "${MCP_TABLE}_ID"
check "getTableMetadata lists ${MCP_TABLE}_ID" $?

call_tool 8 queryDatabase "{\"sql\":\"SELECT COUNT(*) AS n FROM $MCP_TABLE\",\"maxRows\":1,\"purpose\":\"mcp-tests\"}"
[ "$STATUS" = 200 ] && has '.result.isError == false' && ! tool_text | grep -qi 'error'
check "queryDatabase runs a count" $?

echo "Refusals (each refused query writes an AIG_SecurityViolation row)"
call_tool 9 queryDatabase "{\"sql\":\"SELECT row_to_json(t) FROM $MCP_TABLE t\",\"maxRows\":1,\"purpose\":\"mcp-tests refusal\"}"
[ "$STATUS" = 200 ] && tool_text | grep -qi 'whole row'
check "queryDatabase refuses a whole row" $?

call_tool 20 readTable "{\"tableName\":\"$MCP_TABLE\",\"columns\":[\"${MCP_TABLE}_ID\"],\"filters\":[{\"column\":\"${MCP_TABLE}_ID\",\"operator\":\"gt\",\"value\":\"0\"}],\"maxRows\":2,\"purpose\":\"mcp-tests\"}"
[ "$STATUS" = 200 ] && has '.result.isError == false' && tool_text | grep -q '"rows"'
check "readTable reads $MCP_TABLE with a filter" $?

call_tool 21 readTable "{\"tableName\":\"$MCP_TABLE\",\"orderBy\":[\"${MCP_TABLE}_ID; DROP TABLE x\"]}"
[ "$STATUS" = 200 ] && tool_text | grep -q 'Order item'
check "readTable refuses an order item that is not a column" $?

# WHERE 1=0: even if both guards (validator, read-only connection) broke, nothing would be deleted
call_tool 10 queryDatabase '{"sql":"DELETE FROM AD_User WHERE 1=0","maxRows":1,"purpose":"mcp-tests refusal"}'
[ "$STATUS" = 200 ] && tool_text | grep -q 'Only SELECT queries are allowed'
check "queryDatabase refuses a DELETE" $?

call_tool 11 noSuchTool '{}'
has '.error.code == -32602'
check "unknown tool: -32602" $?

echo ""
echo "Passed: $PASSED  Failed: $FAILED"
[ "$FAILED" -eq 0 ]
