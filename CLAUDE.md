
<!-- local-build-link -->
> **Local build setup:** see [iDempiereCLDE/LOCAL_BUILD.md](../iDempiereCLDE/LOCAL_BUILD.md) for the one-time `~/.m2/settings.xml` configuration
> that lets `mvn verify` resolve P2 artifacts from sibling local builds instead of S3.

- put tests into com.cloudempiere.ai.test bundle (local test bundle)
- use @UnitTest, @IntegrationTest, @E2ETest annotations from com.cloudempiere.ai.test.categories
- use bash script for testing: ./run-unit-tests.sh (unit), ./run-unit-tests.sh --integration (integration, on the local v14 database; docs/TESTING.md)
- iDempiere v14, Java 17: build with `JAVA_HOME` set to Corretto 17 (the default may still be Java 11)
- the developer does not use Eclipse: run `mvn compile` before `./run-unit-tests.sh` when main code changed, since the runner uses `target/classes`
- migrations: PostgreSQL only, in `migration/postgresql`; don't add or update `migration/oracle` (ADR-073)
- debug log level must be at least warning so the developer can see it in the server console

## Run Maven through `mvn-locked.sh` (OPS-129)

Builds and tests on one machine share a Maven repository. So where this repo's instructions say `mvn` or `./mvnw`, run this
instead, from the same folder and with the same arguments:

```bash
<your iDempiereCLDE checkout>/scripts/mvn-locked.sh clean verify -DskipTests
```

Use `verify`, not `install`, except for a step that installs a parent POM. `mvn-locked.sh` ignores bundles installed in the
shared repository, so name the core you compile against: see *Worktrees share one Maven repository* in iDempiereCLDE's
`CLAUDE.md`. CI runs Maven directly, unchanged.
