# MCP end-to-end checks

Checks of the AI MCP server that the `com.cloudempiere.ai.mcp` bundle serves at `POST https://<server>/ai-mcp`
(`McpServlet`), run against a running iDempiere with plain curl and jq.

```
run-all.sh ──HTTP──▶ /ai-mcp (McpServlet) ──▶ McpRequestHandler ──▶ McpProtocol ──▶ ERPTools ──▶ database
```

The unit tests `McpServletTest`, `McpRequestHandlerTest` and `McpProtocolTest` cover the same layers without a
server and run in CI. This script is the check on a real server: the token service, the caller's role and the
database.

## Prerequisites

1. A running server with the AI bundles, `com.cloudempiere.ai.mcp` included. The log shows
   `AI MCP server endpoint ready at /ai-mcp`.
2. A caller whose role has AI access and an AI provider, as in
   [docs/guides/mcp-server-setup.md](../docs/guides/mcp-server-setup.md) (steps 1 to 3).
3. `curl` and `jq`.

## Run

```bash
# with a token you already have
MCP_URL=https://<server>/ai-mcp MCP_TOKEN=<access token> ./mcp-tests/run-all.sh

# or let scripts/idempiere-mcp-token.sh get one with the caller's PIN
export IDEMPIERE_URL=https://<server> IDEMPIERE_CLIENT_ID=<app client> IDEMPIERE_USER=<e-mail> IDEMPIERE_PIN=<PIN>
./mcp-tests/run-all.sh
```

| Variable | Meaning |
|---|---|
| `MCP_URL` | the endpoint; default `$IDEMPIERE_URL/ai-mcp` |
| `MCP_TOKEN` | the caller's access token, without `Bearer `; without it `scripts/idempiere-mcp-token.sh` gets one |
| `MCP_TABLE` | a table the caller's role may read; default `C_BPartner` |
| `MCP_INSECURE` | `1` accepts a self-signed certificate (a local server on `https://localhost:8443`); only for the checks themselves, so set `MCP_TOKEN` there: `scripts/idempiere-mcp-token.sh` does not accept such a certificate |

Take the token from 1Password or the environment; do not paste it into a chat or commit it. The script never writes
it to its log.

Exit code 0 means every check passed. Each request and reply is logged in `mcp-tests/results/` (ignored by git).

## What it checks

| Group | Check |
|---|---|
| Transport | no token: 401 with `WWW-Authenticate: Bearer`; a wrong token: 401; GET: 405 |
| Protocol | `initialize` (version, server name `cloudempiere-ai`, tools capability); a notification: 202 without body; `ping`; an unknown method: -32601; malformed JSON: 400 with -32700 |
| Tools | `tools/list` has `listTables`, `getTableMetadata`, `queryDatabase`, each with an object input schema; `listTables` and `getTableMetadata` find `MCP_TABLE`; `queryDatabase` runs a count |
| Refusals | `queryDatabase` refuses a whole row (`row_to_json`) and a `DELETE … WHERE 1=0`; an unknown tool: -32602 |

Each refused query also writes an `AIG_SecurityViolation` row, which the AI Provider window shows in its
"AI Security Violation" tab.

Every tool parameter has a name (`@P(name = ...)`), e.g. `queryDatabase` takes `sql`, `maxRows` and `purpose`; until
CLD-3132 the older tools showed `arg0`, `arg1`, .... The descriptions in `tools/list` say what each one is.

## Other MCP clients

MCP Inspector works against the same endpoint: `npx @modelcontextprotocol/inspector`, transport *Streamable HTTP*,
URL `https://<server>/ai-mcp`, header `Authorization: Bearer <token>`.
