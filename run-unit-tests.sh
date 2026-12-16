#!/bin/bash
# Run AI plugin unit tests from CLI
# Tests are located in com.cloudempiere.ai.test (local test bundle)
# Requires iDempiere classes for CLogger, etc.
#
# Usage:
#   ./run-unit-tests.sh                           # Run all unit tests
#   ./run-unit-tests.sh AIRequestTest             # Run specific test class
#   ./run-unit-tests.sh -v                        # Run all tests with verbose logging
#   ./run-unit-tests.sh -v AIMessageTest          # Run specific test with verbose logging
#   ./run-unit-tests.sh --integration             # Run the integration tests on a database (Tycho, see below)
#   ./run-unit-tests.sh --integration ProviderAccessDbTest   # One integration test class
#   ./run-unit-tests.sh --all                     # Unit tests, then the integration tests
#   ./run-unit-tests.sh --integration --live      # Keep the provider keys of this shell (paid calls possible)
#   ./run-unit-tests.sh --coverage                # Also measure coverage (JaCoCo): target/jacoco/html, report.csv
#
# Environment:
#   IDEMPIERE_DIR   iDempiereCLDE/core to take org.adempiere.base from; without it the bundle Tycho
#                   downloaded during `mvn compile` (~/.m2/repository/p2/osgi/bundle/org.adempiere.base) is used
#   IDEMPIERE_HOME  --integration: the folder with the idempiere.properties of the database to test on
#                   (default ~/idempiere-run/v14, the local v14 server: database cloudempiere_dev on port 5435)
#   AI_IT_MAVEN_ARGS      --integration: extra Maven arguments (default -P '!cloudempiere-local': the S3 P2 channels)
#
# Provider keys (ANTHROPIC_API_KEY, AWS_*, ...) are removed from the integration run unless --live is given, so a
# normal run never calls a paid model. A paid test also needs its own switch (LiveModelTest: -Dai.live.provider).
#
# Testing Pyramid Profiles:
#   Default: unit tests only (fast, no external deps)
#   --integration: every @IntegrationTest, in the OSGi test runtime of Tycho on the database of IDEMPIERE_HOME
#                  (`mvnw clean verify -Pintegration`, docs/TESTING.md). The tests on AbstractTestCase log in to
#                  Garden World and roll their transaction back; the RAG tests write outside it and clean up.
#                  The database needs the plugin's migrations (migration/postgresql) applied.
#   --all: the unit tests, then the integration tests

set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$SCRIPT_DIR"

# Parse arguments
VERBOSE=false
COVERAGE=false
TEST_FILTER=""
TEST_PROFILE="unit"
LIVE=false

while [[ $# -gt 0 ]]; do
    case $1 in
        -v|--verbose)
            VERBOSE=true
            shift
            ;;
        --integration)
            TEST_PROFILE="integration"
            shift
            ;;
        --all)
            TEST_PROFILE="all"
            shift
            ;;
        --coverage)
            COVERAGE=true
            shift
            ;;
        --live)
            LIVE=true
            shift
            ;;
        *)
            TEST_FILTER="$1"
            shift
            ;;
    esac
done

# Java 17 (iDempiere v14). JAVA_HOME may point at the Java 11 used for v10 work: then look for a Java 17.
java_major() {
    "$1/bin/java" -version 2>&1 | awk -F'"' '/version/ { split($2, v, "."); print (v[1] == "1" ? v[2] : v[1]) }'
}
JAVA_MAJOR=""
[ -n "$JAVA_HOME" ] && JAVA_MAJOR=$(java_major "$JAVA_HOME")
if [ "${JAVA_MAJOR:-0}" -lt 17 ]; then
    JAVA_17_HOME=$(/usr/libexec/java_home -v 17 2>/dev/null || true)
    if [ -z "$JAVA_17_HOME" ] && [ -d "/Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home" ]; then
        JAVA_17_HOME="/Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home"
    fi
    if [ -z "$JAVA_17_HOME" ]; then
        echo "ERROR: Java 17 not found. Please install Java 17 (Corretto) or set JAVA_HOME to it."
        exit 1
    fi
    [ -n "$JAVA_HOME" ] && echo "JAVA_HOME is Java ${JAVA_MAJOR:-unknown}, using Java 17 instead"
    export JAVA_HOME="$JAVA_17_HOME"
fi

# --integration: the integration tests run in Tycho's OSGi test runtime against a real database, not on this
# script's plain JVM: AbstractTestCase needs the OSGi services and a login to Garden World.
run_integration_tests() {
    local home="${IDEMPIERE_HOME:-$HOME/idempiere-run/v14}"
    local props="$home/idempiere.properties"
    if [ ! -f "$props" ]; then
        echo "ERROR: no idempiere.properties in $home"
        echo "       Set IDEMPIERE_HOME to a server folder whose idempiere.properties points at a Garden World database."
        return 1
    fi
    # where the database is, read from the Connection line; the user and password stay in the file
    local db_host db_port db_name
    db_host=$(sed -n 's/.*DBhost\\=\([^,]*\).*/\1/p' "$props" | head -1)
    db_port=$(sed -n 's/.*DBport\\=\([^,]*\).*/\1/p' "$props" | head -1)
    db_name=$(sed -n 's/.*DBname\\=\([^,]*\).*/\1/p' "$props" | head -1)
    echo "=== AI Plugin Integration Tests ==="
    echo "Java: $JAVA_HOME"
    echo "idempiere.home: $home"
    echo "Database: $db_name on $db_host:$db_port"
    if [ -n "$db_host" ] && [ -n "$db_port" ] && ! (exec 3<>"/dev/tcp/$db_host/$db_port") 2>/dev/null; then
        echo "ERROR: nothing answers on $db_host:$db_port. Start the database first (docker start <container>)."
        return 1
    fi
    local args=(-B clean verify -Pintegration -DskipTests=false "-Didempiere.home=$home")
    if [ -n "$TEST_FILTER" ]; then
        args+=("-Dtest=$TEST_FILTER" -Dsurefire.failIfNoSpecifiedTests=false)
        echo "Filter: $TEST_FILTER"
    fi
    # shellcheck disable=SC2206 # AI_IT_MAVEN_ARGS is a list of words on purpose
    local extra=(${AI_IT_MAVEN_ARGS:--P !cloudempiere-local})
    echo ""
    echo "./mvnw ${args[*]} ${extra[*]}"
    echo ""
    # no paid model calls unless asked: the provider keys of this shell stay out of the test JVM
    local unset=()
    if [ "$LIVE" != true ]; then
        local v
        for v in ANTHROPIC_API_KEY OPENAI_API_KEY GOOGLE_API_KEY GEMINI_API_KEY AWS_ACCESS_KEY_ID \
                 AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN AWS_PROFILE AWS_BEARER_TOKEN_BEDROCK; do
            unset+=(-u "$v")
        done
        echo "Provider keys removed from the test run (--live keeps them)"
    else
        echo "--live: provider keys of this shell are passed on; paid calls are possible"
    fi
    local code=0
    env "${unset[@]}" ./mvnw "${args[@]}" "${extra[@]}" || code=$?
    local reports="$TEST_BUNDLE_REPORTS"
    if compgen -G "$reports/*.xml" > /dev/null; then
        echo ""
        echo "=== Integration test results ==="
        # one line per class from the Surefire XML reports; the class name comes from the file name, because a
        # report's name attribute is the class's @DisplayName
        local f cls head t fl e sk
        local tt=0 tf=0 te=0 ts=0
        for f in "$reports"/TEST-*.xml; do
            cls=$(basename "$f" .xml); cls=${cls##*.}
            head=$(grep -m1 -o '<testsuite [^>]*>' "$f")
            t=$(echo "$head" | sed -n 's/.* tests="\([0-9]*\)".*/\1/p')
            fl=$(echo "$head" | sed -n 's/.* failures="\([0-9]*\)".*/\1/p')
            e=$(echo "$head" | sed -n 's/.* errors="\([0-9]*\)".*/\1/p')
            sk=$(echo "$head" | sed -n 's/.* skipped="\([0-9]*\)".*/\1/p')
            printf "  %-32s %4d tests  %d failed  %d errors  %d skipped\n" "$cls" "${t:-0}" "${fl:-0}" "${e:-0}" "${sk:-0}"
            tt=$((tt + ${t:-0})); tf=$((tf + ${fl:-0})); te=$((te + ${e:-0})); ts=$((ts + ${sk:-0}))
        done
        printf "  %-32s %4d tests  %d failed  %d errors  %d skipped\n" "TOTAL" "$tt" "$tf" "$te" "$ts"
        echo "Reports: $reports"
    fi
    echo ""
    if [ $code -eq 0 ]; then echo "=== All Integration Tests Passed ==="; else echo "=== Integration Tests Failed ==="; fi
    return $code
}
TEST_BUNDLE_REPORTS="$SCRIPT_DIR/com.cloudempiere.ai.test/target/surefire-reports"

if [ "$TEST_PROFILE" = "integration" ]; then
    run_integration_tests
    exit $?
fi
RUN_INTEGRATION_AFTER=false
if [ "$TEST_PROFILE" = "all" ]; then
    # the unit tests on this JVM first, then the integration tests in Tycho; a filter applies to both
    TEST_PROFILE="unit"
    RUN_INTEGRATION_AFTER=true
fi

echo "=== AI Plugin Unit Test Runner ==="
echo "Java: $JAVA_HOME"
echo "Profile: $TEST_PROFILE"
if [ "$VERBOSE" = true ]; then
    echo "Mode: VERBOSE (detailed logging enabled)"
fi
echo ""

# Directories
# iDempiereCLDE keeps upstream iDempiere under core/ since the Phase 2.R restructure
# IDEMPIERE_DIR may be set from outside (a worktree under ~/wt, CI); it points at iDempiereCLDE/core.
if [ -z "$IDEMPIERE_DIR" ]; then
    IDEMPIERE_DIR="$SCRIPT_DIR/../iDempiereCLDE/core"
    [ -d "$IDEMPIERE_DIR" ] || IDEMPIERE_DIR="$SCRIPT_DIR/../iDempiereCLDE"
fi
TEST_BUNDLE_DIR="$SCRIPT_DIR/com.cloudempiere.ai.test"
TEST_SRC_DIR="$TEST_BUNDLE_DIR/src"
LIB_DIR="$SCRIPT_DIR/lib"
BUILD_DIR="$SCRIPT_DIR/target/test-classes"
# Multi-module project - collect all module target/classes directories
CLASSES_DIRS=(
    "$SCRIPT_DIR/com.cloudempiere.ai.core/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.ai.plugin/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.ai.deps/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.ai.sales/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.ai.purchasing/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.ai.support/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.ai.inventory/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.ai.kb/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.ai.mcp/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.command.ai/target/classes"
    "$SCRIPT_DIR/com.cloudempiere.ai.theme/target/classes"
)

# Check test bundle exists
if [ ! -d "$TEST_SRC_DIR" ]; then
    echo "ERROR: Test source directory not found: $TEST_SRC_DIR"
    echo "       Make sure com.cloudempiere.ai.test bundle is set up."
    exit 1
fi

# Download test dependencies if not present
JUNIT_VERSION="5.10.2"
ASSERTJ_VERSION="3.25.3"
TEST_LIB_DIR="$SCRIPT_DIR/target/test-lib"

mkdir -p "$TEST_LIB_DIR"
# start clean: classes of tests deleted or only present on another branch would still be scanned and run
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR"

# Download JUnit and AssertJ jars if needed
download_if_missing() {
    local file="$1"
    local url="$2"
    if [ ! -f "$TEST_LIB_DIR/$file" ]; then
        echo "Downloading $file..."
        curl -sL -o "$TEST_LIB_DIR/$file" "$url"
    fi
}

download_if_missing "junit-platform-console-standalone-1.10.2.jar" \
    "https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/1.10.2/junit-platform-console-standalone-1.10.2.jar"
download_if_missing "assertj-core-$ASSERTJ_VERSION.jar" \
    "https://repo1.maven.org/maven2/org/assertj/assertj-core/$ASSERTJ_VERSION/assertj-core-$ASSERTJ_VERSION.jar"
# Imported from the target platform, not embedded: Caffeine by org.adempiere.base (CacheMgt; PO and Query need it),
# the SLF4J API by LangChain4j
CAFFEINE_VERSION="3.1.8"
download_if_missing "caffeine-$CAFFEINE_VERSION.jar" \
    "https://repo1.maven.org/maven2/com/github/ben-manes/caffeine/caffeine/$CAFFEINE_VERSION/caffeine-$CAFFEINE_VERSION.jar"
SLF4J_VERSION="1.7.36"
download_if_missing "slf4j-api-$SLF4J_VERSION.jar" \
    "https://repo1.maven.org/maven2/org/slf4j/slf4j-api/$SLF4J_VERSION/slf4j-api-$SLF4J_VERSION.jar"
# McpServlet (com.cloudempiere.ai.mcp): the servlet API and the OSGi framework API (FrameworkUtil, ServiceTracker),
# which the server provides; outside OSGi FrameworkUtil finds no bundle and the servlet starts without services
download_if_missing "javax.servlet-api-3.1.0.jar" \
    "https://repo1.maven.org/maven2/javax/servlet/javax.servlet-api/3.1.0/javax.servlet-api-3.1.0.jar"
download_if_missing "osgi.core-8.0.0.jar" \
    "https://repo1.maven.org/maven2/org/osgi/osgi.core/8.0.0/osgi.core-8.0.0.jar"

# Jars a bundle declares in its MANIFEST Bundle-ClassPath. Its lib/ can also hold stale versions of the same
# libraries (e.g. LangChain4j 0.35.0 next to 1.20.0), so the directory is not globbed.
bundle_classpath_jars() {
    local bundle="$1"
    local manifest="$bundle/META-INF/MANIFEST.MF"
    [ -f "$manifest" ] || return 0
    # join the manifest's continuation lines (they start with one space) before reading the header
    tr -d '\r' < "$manifest" \
        | awk '/^ / { h = h substr($0, 2); next } { if (h ~ /^Bundle-ClassPath:/) print h; h = $0 } END { if (h ~ /^Bundle-ClassPath:/) print h }' \
        | sed 's/^Bundle-ClassPath://' | tr -d ' ' | tr ',' '\n' | grep '\.jar$' \
        | while read -r jar; do
            [ -f "$bundle/$jar" ] && echo "$bundle/$jar"
        done
    return 0
}

# Build classpath - main classes first from all modules
CLASSPATH=""
for classes_dir in "${CLASSES_DIRS[@]}"; do
    if [ -d "$classes_dir" ]; then
        if [ -z "$CLASSPATH" ]; then
            CLASSPATH="$classes_dir"
        else
            CLASSPATH="$CLASSPATH:$classes_dir"
        fi
    fi
done

# Add AI plugin lib jars (from root lib/ if it exists)
if [ -d "$LIB_DIR" ]; then
    for jar in "$LIB_DIR"/*.jar; do
        [ -f "$jar" ] && CLASSPATH="$CLASSPATH:$jar"
    done
fi

# Add the embedded jars of each module bundle (LangChain4j in deps, AWS SDK in core, ...)
for classes_dir in "${CLASSES_DIRS[@]}"; do
    for jar in $(bundle_classpath_jars "${classes_dir%/target/classes}"); do
        CLASSPATH="$CLASSPATH:$jar"
    done
done

# Add iDempiere base classes (needed for CLogger, DB, etc.)
IDEMPIERE_BASE_CLASSES="$IDEMPIERE_DIR/org.adempiere.base/target/classes"
if [ -d "$IDEMPIERE_BASE_CLASSES" ]; then
    CLASSPATH="$CLASSPATH:$IDEMPIERE_BASE_CLASSES"
else
    # Try using the p2 repository jar
    IDEMPIERE_BASE_JAR=$(find "$IDEMPIERE_DIR/org.idempiere.p2/target/repository/plugins" -name "org.adempiere.base_*.jar" 2>/dev/null | head -1)
    # No sibling iDempiereCLDE (CI, a fresh clone): use the bundle Tycho downloaded from the core P2 during `mvn compile`
    if [ -z "$IDEMPIERE_BASE_JAR" ]; then
        P2_CACHE="${MAVEN_REPO:-$HOME/.m2/repository}/p2/osgi/bundle/org.adempiere.base"
        IDEMPIERE_BASE_JAR=$(ls -d "$P2_CACHE"/*/ 2>/dev/null | sort | tail -1)
        [ -n "$IDEMPIERE_BASE_JAR" ] && IDEMPIERE_BASE_JAR=$(ls "$IDEMPIERE_BASE_JAR"org.adempiere.base-*.jar 2>/dev/null | head -1)
    fi
    if [ -n "$IDEMPIERE_BASE_JAR" ]; then
        echo "iDempiere base: $IDEMPIERE_BASE_JAR"
        CLASSPATH="$CLASSPATH:$IDEMPIERE_BASE_JAR"
        # its embedded libraries (Bundle-ClassPath lib/*.jar) are not visible on a plain classpath: extract them
        BASE_LIB_DIR="$SCRIPT_DIR/target/idempiere-base-lib"
        rm -rf "$BASE_LIB_DIR" && mkdir -p "$BASE_LIB_DIR"
        (cd "$BASE_LIB_DIR" && unzip -qo "$IDEMPIERE_BASE_JAR" 'lib/*.jar' 2>/dev/null || true)
        for jar in "$BASE_LIB_DIR"/lib/*.jar; do
            [ -f "$jar" ] && CLASSPATH="$CLASSPATH:$jar"
        done
    else
        echo "WARNING: iDempiere base classes not found. Some tests may fail."
    fi
fi

# Add iDempiere base lib jars (JSON, etc.)
IDEMPIERE_BASE_LIB="$IDEMPIERE_DIR/org.adempiere.base/lib"
if [ -d "$IDEMPIERE_BASE_LIB" ]; then
    for jar in "$IDEMPIERE_BASE_LIB"/*.jar; do
        [ -f "$jar" ] && CLASSPATH="$CLASSPATH:$jar"
    done
fi

# Bundles of other repos that the AI bundles require, as Tycho downloaded them from the P2 repositories during
# `mvn compile`: the command layer and the document inbox (iDempiereCLDE extracted-libs) for the bridge
# `mvn compile` leaves them in Tycho's download cache (.cache/tycho/https/<host>/<path>/<bundle>_<version>.jar),
# `mvn install` also in p2/osgi/bundle; the local repository can be ~/.m2/repository or a per-line one
# (~/.m2/repository-idempiere-NN). The newest qualifier wins.
for bundle in com.cloudempiere.command com.cloudempiere.dms.api; do
    P2_BUNDLE_JAR=$(find "${MAVEN_REPO:-$HOME/.m2/repository}" "$HOME"/.m2/repository-* \
            \( -path '*/.cache/tycho/*' -name "${bundle}_*.jar" \) -o \( -path "*/p2/osgi/bundle/$bundle/*" -name "$bundle-*.jar" \) \
            2>/dev/null | awk -F'[_-]' '{ print $NF "\t" $0 }' | sort | tail -1 | cut -f2)
    if [ -n "$P2_BUNDLE_JAR" ]; then
        CLASSPATH="$CLASSPATH:$P2_BUNDLE_JAR"
    else
        echo "WARNING: $bundle not found in the P2 cache; run mvn compile first. Its tests will fail."
    fi
done

# Add test lib jars
for jar in "$TEST_LIB_DIR"/*.jar; do
    [ -f "$jar" ] && CLASSPATH="$CLASSPATH:$jar"
done

# Check if main classes are compiled (at least one module should have compiled classes)
FOUND_CLASSES=false
for classes_dir in "${CLASSES_DIRS[@]}"; do
    if [ -d "$classes_dir" ] && [ -n "$(ls -A $classes_dir 2>/dev/null)" ]; then
        FOUND_CLASSES=true
        break
    fi
done

if [ "$FOUND_CLASSES" = false ]; then
    echo "ERROR: Main classes not compiled. Run 'mvn compile' first or build in Eclipse."
    echo "       Looking for classes in module target/classes directories"
    exit 1
fi

echo "Compiling tests..."

# Unit tests only (fast, no external deps): /unit/, the test categories and the test support utilities.
# /integration/ runs in Tycho (--integration); /component/ may need the ZK framework.
ALL_JAVA_FILES=$(find "$TEST_SRC_DIR" -name "*.java" 2>/dev/null | \
    grep -E "/(unit|categories|support)/" | \
    grep -v "/component/" || true)

if [ -z "$ALL_JAVA_FILES" ]; then
    echo "No Java files found in $TEST_SRC_DIR"
    exit 1
fi

echo "Found Java files:"
echo "$ALL_JAVA_FILES" | while read f; do echo "  - $(basename $f)"; done
echo ""

# Compile all Java files (tests + utilities)
"$JAVA_HOME/bin/javac" -d "$BUILD_DIR" \
    -cp "$CLASSPATH" \
    --release 17 \
    $ALL_JAVA_FILES

# OSGi component descriptors sit at the bundle root, not in target/classes; tests read them as resources
for classes_dir in "${CLASSES_DIRS[@]}"; do
    osgi_inf="${classes_dir%/target/classes}/OSGI-INF"
    if [ -d "$osgi_inf" ]; then
        mkdir -p "$BUILD_DIR/OSGI-INF"
        find "$osgi_inf" -maxdepth 1 -name '*.xml' -exec cp {} "$BUILD_DIR/OSGI-INF/" \;
    fi
done

echo "Compilation successful!"
echo ""

# Run tests using JUnit Platform Console
echo "Running tests..."
echo "================="

# Build JUnit command with optional verbose flag and tag filtering
JAVA_OPTS=""
DETAILS_MODE="tree"
TAG_OPTS=""

if [ "$VERBOSE" = true ]; then
    JAVA_OPTS="-Dtest.verbose=true -Dtest.debug=true"
    DETAILS_MODE="verbose"
fi

# Unit tests only: an @IntegrationTest method under unit/ runs with --integration, in Tycho
TAG_OPTS="--include-tag unit --exclude-tag integration --exclude-tag e2e"

JACOCO_DIR="$SCRIPT_DIR/target/jacoco"
if [ "$COVERAGE" = true ]; then
    JACOCO_VERSION="0.8.12"
    download_if_missing "org.jacoco.agent-$JACOCO_VERSION-runtime.jar" \
        "https://repo1.maven.org/maven2/org/jacoco/org.jacoco.agent/$JACOCO_VERSION/org.jacoco.agent-$JACOCO_VERSION-runtime.jar"
    download_if_missing "org.jacoco.cli-$JACOCO_VERSION-nodeps.jar" \
        "https://repo1.maven.org/maven2/org/jacoco/org.jacoco.cli/$JACOCO_VERSION/org.jacoco.cli-$JACOCO_VERSION-nodeps.jar"
    rm -rf "$JACOCO_DIR" && mkdir -p "$JACOCO_DIR"
    JAVA_OPTS="$JAVA_OPTS -javaagent:$TEST_LIB_DIR/org.jacoco.agent-$JACOCO_VERSION-runtime.jar=destfile=$JACOCO_DIR/unit.exec,includes=com.cloudempiere.ai.*,excludes=com.cloudempiere.ai.test.*"
fi

JUNIT_CMD="$JAVA_HOME/bin/java $JAVA_OPTS -jar $TEST_LIB_DIR/junit-platform-console-standalone-1.10.2.jar --classpath $BUILD_DIR:$CLASSPATH"

if [ -n "$TEST_FILTER" ]; then
    # Run specific test class or pattern
    echo "Filter: $TEST_FILTER"
    $JUNIT_CMD \
        --select-class "com.cloudempiere.ai.test.${TEST_FILTER}" \
        $TAG_OPTS \
        --details $DETAILS_MODE 2>/dev/null || \
    $JUNIT_CMD \
        --scan-class-path "$BUILD_DIR" \
        --include-classname ".*${TEST_FILTER}.*" \
        $TAG_OPTS \
        --details $DETAILS_MODE
else
    # Run all tests matching profile
    EXIT_CODE=0
    $JUNIT_CMD \
        --scan-class-path "$BUILD_DIR" \
        --include-classname ".*Test$" \
        $TAG_OPTS \
        --details $DETAILS_MODE || EXIT_CODE=$?
fi

EXIT_CODE=${EXIT_CODE:-0}

if [ "$COVERAGE" = true ] && [ -f "$JACOCO_DIR/unit.exec" ]; then
    REPORT_ARGS=""
    for classes_dir in "${CLASSES_DIRS[@]}"; do
        [ -d "$classes_dir" ] || continue
        REPORT_ARGS="$REPORT_ARGS --classfiles $classes_dir"
        src="${classes_dir%/target/classes}/src"
        [ -d "$src" ] && REPORT_ARGS="$REPORT_ARGS --sourcefiles $src"
    done
    "$JAVA_HOME/bin/java" -jar "$TEST_LIB_DIR/org.jacoco.cli-$JACOCO_VERSION-nodeps.jar" report "$JACOCO_DIR/unit.exec" \
        $REPORT_ARGS --html "$JACOCO_DIR/html" --csv "$JACOCO_DIR/report.csv" --quiet
    echo ""
    echo "=== Line coverage (unit tests) ==="
    # CSV columns: GROUP,PACKAGE,CLASS,INSTRUCTION_MISSED,INSTRUCTION_COVERED,BRANCH_MISSED,BRANCH_COVERED,LINE_MISSED($8),LINE_COVERED($9)
    awk -F, 'NR > 1 { split($2, p, "."); b = p[1] "." p[2] "." p[3] "." p[4]; m[b] += $8; c[b] += $9; tm += $8; tc += $9 }
        END { for (b in m) printf "  %-40s %5.1f %%  (%d / %d lines)\n", b, 100 * c[b] / (m[b] + c[b]), c[b], m[b] + c[b];
              printf "  %-40s %5.1f %%  (%d / %d lines)\n", "TOTAL", 100 * tc / (tm + tc), tc, tm + tc }' \
        "$JACOCO_DIR/report.csv" | sort
    echo "Report: $JACOCO_DIR/html/index.html"
fi

echo ""
if [ $EXIT_CODE -eq 0 ]; then
    echo "=== All Tests Passed ==="
else
    echo "=== Some Tests Failed ==="
fi

if [ "$RUN_INTEGRATION_AFTER" = true ]; then
    echo ""
    run_integration_tests || EXIT_CODE=$?
fi

exit $EXIT_CODE
