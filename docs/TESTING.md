# Testing com.cloudempiere.ai

All tests live in the fragment `com.cloudempiere.ai.test` and carry one tag annotation from
`com.cloudempiere.ai.test.categories`: `@UnitTest`, `@IntegrationTest` or `@E2ETest` ([ADR-032](adr/032-testing-strategy.md)).
The tiers follow the three kinds of plugin test on docs.idempiere.org
([Testing plugins](https://docs.idempiere.org/docs/basic-development/testing/testing-plugins)).

| Tier | Runs on | Needs | Where it runs |
|---|---|---|---|
| `@UnitTest` | plain JVM, JUnit 5 | the compiled bundles only | every push and PR in GitHub Actions; locally with `./run-unit-tests.sh` |
| `@IntegrationTest` | OSGi runtime, `org.idempiere.test.AbstractTestCase` | a Garden World database, `idempiere.properties`; provider keys for the provider tests | locally with `./run-unit-tests.sh --integration`, not in CI (CLD-3187) |
| `@E2ETest` | a running server | server, database, browser or MCP client | locally only |

## Unit tests

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home
./mvnw compile                         # after any change to main code: the runner uses target/classes
./run-unit-tests.sh                    # all unit tests
./run-unit-tests.sh InputGuardTest     # one class
./run-unit-tests.sh --coverage         # with JaCoCo: target/jacoco/html/index.html, target/jacoco/report.csv
```

The runner takes `org.adempiere.base` from `IDEMPIERE_DIR` (default: the sibling `../iDempiereCLDE/core`) and,
when that is missing, from the bundle Tycho downloaded during `mvnw compile`. In a worktree under `~/wt`, set
`IDEMPIERE_DIR` or rely on the downloaded bundle.

Rules for a unit test:
- No database, no `Env` login, no network. Code that needs them is an integration test.
- Test through the public API of the class. Use Mockito or a small fake for collaborators.
- One behaviour per test; name it after the behaviour (`leavesBusinessIdsAlone`), not the method.
- Pin what a pattern must leave alone as well as what it must catch (see `GuardrailDetectorsTest`).

## Integration tests

They extend `AbstractTestCase`, which starts iDempiere and logs in to Garden World; each test runs in its own
transaction that is rolled back afterwards. Rules from docs.idempiere.org
([Writing core tests](https://docs.idempiere.org/docs/basic-development/testing/core-tests/writing-core-tests)):
pass `getTrxName()` to every model, `Query` and `DB` call; use `DictionaryIDs`, never raw IDs; do not change shared
Garden World records; do not depend on today's date or on test order.

```bash
./run-unit-tests.sh --integration                        # all integration tests, on the local v14 database
./run-unit-tests.sh --integration ProviderAccessDbTest   # one class
./run-unit-tests.sh --all                                # unit tests, then integration tests
IDEMPIERE_HOME=/path/to/server ./run-unit-tests.sh --integration   # another database
```

The runner takes the database from the `idempiere.properties` in `IDEMPIERE_HOME` (default `~/idempiere-run/v14`:
`cloudempiere_dev` on port 5435), checks that it answers, and runs

```bash
./mvnw -B clean verify -Pintegration -DskipTests=false -Didempiere.home=$IDEMPIERE_HOME -P '!cloudempiere-local'
```

with `-Dtest=<class> -Dsurefire.failIfNoSpecifiedTests=false` for one class; `AI_IT_MAVEN_ARGS` replaces the
`-P '!cloudempiere-local'`. It ends with one line per class (tests, failed, errors, skipped) from the Surefire
reports in `com.cloudempiere.ai.test/target/surefire-reports`. The run starts with `clean`, so run `./mvnw compile`
again before the next unit run if you change main code in between.

The database must have the plugin's migrations (`migration/postgresql`) applied; a test of a missing table or
setting fails rather than skips. The local database is shared with other servers on the machine: the tests roll
their transaction back, and the RAG tests delete what they wrote outside it. Two classes must commit, because core
reads it outside the test transaction: `RequestCommandDbTest` (roles) and `AIGEmbeddingStoreTest` (a column access
exclusion for the Garden World user role, removed in `finally`). Both are `@Isolated`; while they run, a server on the
same database can see those rows.

Why not in CI: GitHub's runners cannot reach a local database, and the local one holds tenant data that must not
leave the machine. Running them in CI needs a Garden World database built there (the upstream seed plus the
migrations of the published server product); that is left for later (CLD-3187).

`clean` matters: a second run without it fails to install the test runtime ("Only one of the following can be
installed at once"), because the previous build is still in `com.cloudempiere.ai.test/target/work`. The runner is
`junit59`; the v14 target platform cannot install the JUnit 5.8 runner (CLD-3135). Locally, build with
`-P '!cloudempiere-local'` unless the sibling P2 builds the local profile points at exist.

Provider tests skip themselves (`assumeTrue`) when `ANTHROPIC_API_KEY` or the AWS credentials are not set.

RAG tests (`AIGEmbeddingStoreTest`, `RagIngestTest`) skip themselves when `AIG_Embedding.Embedding` is not
`vector(1024)` (pgvector and migration `202612120100_CLD-3136.sql`); `RagIngestTest` also needs the process migration
`202612120105_CLD-3136.sql`. They use a fake embedding model (`UsageCountingEmbeddingModel.setTestModel`), so no
embedding service is called. The RAG store writes outside the test transaction, as in production, so `RagIngestTest`
deletes the rows it made afterwards.

## MCP end-to-end checks

`mcp-tests/run-all.sh` checks the AI MCP server (`McpServlet`, `POST <server>/ai-mcp`) on a running server with
curl and jq: the token check, the protocol (initialize, ping, notifications, errors), `tools/list`, calls of
`listTables`, `getTableMetadata`, `queryDatabase` and `readTable`, and refused queries. Setup and variables:
[mcp-tests/README.md](../mcp-tests/README.md). The servlet itself also has a unit test, `McpServletTest`, that runs
in CI.

## Coverage baseline

Unit tier, 2026-12-11, master 0422a74 plus CLD-3134 (830 tests, all green): **14.5 %** of lines
(2,291 of 15,775). By package:

| Package | Lines covered |
|---|---|
| `guardrails` | 87.6 % |
| `mcp` | 73.5 % |
| `core` | 71.6 % |
| `error` | 30.9 % |
| `provider` | 22.6 % |
| `database` | 18.9 % |
| `util` | 13.5 % |
| `rag` | 6.9 % |
| `model` | 0.7 % |
| `component` (ZK UI), `context`, `event`, `health`, `observability`, `kb`, `sales`, `inventory`, `purchasing`, `support`, `orchestrator` | 0 % |

Much of the 0 % code needs a running server (ZK components, event handlers, DB-backed models); it is the target of
integration tests, not unit tests. CI prints the current numbers in the job summary.
