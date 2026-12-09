#!/bin/sh
# Assert the Kotlin suite actually ran, and that nothing skipped.
#
# Counts come from the surefire XML reports, not from the build log.
#
# The first version of this check grepped the log for '^[INFO] Tests run:' and
# was WRONG. When anything skips, Maven prints the SUMMARY line as [WARNING],
# so the grep fell through to the last PER-CLASS [INFO] line and reported that
# one class's numbers as the whole suite's: it read "20 tests, 0 skipped" from
# a run of 129 with 2 skipped, and would have passed a build it exists to
# fail. Caught by running the step against a deliberately-skipping build
# before committing the workflow.
#
# The second version was correct and written in Python, which is not in
# maven:3.9-eclipse-temurin-17 -- the image CI runs this job in. awk is.
# A check that cannot execute where it is deployed is not a check.
#
# Two assertions, for two different failures:
#
#   * a FLOOR on the test count, which catches a run that discovered nothing.
#     A suite that finds no tests exits 0 and prints almost nothing, which is
#     indistinguishable from a passing build unless the count is asserted.
#   * ZERO skipped. The cross-language parity checks skip when the Python SDK
#     source is absent, and a skip and a pass are indistinguishable in an exit
#     code. With EVENTIUM_SDK_PARITY_REQUIRED set a skip should be impossible,
#     so one means something broke.
#
# Usage:  sh ci/assert_suite.sh [MIN_TESTS] [--allow-skips]

set -eu

MIN="${1:-120}"
ALLOW_SKIPS="${2:-}"
REPORTS="${REPORTS:-target/surefire-reports}"

if [ ! -d "$REPORTS" ]; then
    echo "::error::no $REPORTS directory; the suite did not run at all"
    exit 1
fi

# shellcheck disable=SC2043
count=$(find "$REPORTS" -name 'TEST-*.xml' | wc -l)
if [ "$count" -eq 0 ]; then
    echo "::error::no surefire reports under $REPORTS; the suite did not run at all"
    exit 1
fi

# Sum the <testsuite> attributes. These are a stable machine format, unlike
# the build log, whose summary line changes severity when anything skips.
# Only the FIRST testsuite element per file is read: a nested rerun element
# would otherwise be counted twice.
summary=$(find "$REPORTS" -name 'TEST-*.xml' -exec cat {} + | awk '
    /<testsuite / && !seen {
        tests = failures = errors = skipped = 0
        if (match($0, /tests="[0-9]+"/))    { tests    = substr($0, RSTART+7, RLENGTH-8) }
        if (match($0, /failures="[0-9]+"/)) { failures = substr($0, RSTART+10, RLENGTH-11) }
        if (match($0, /errors="[0-9]+"/))   { errors   = substr($0, RSTART+8, RLENGTH-9) }
        if (match($0, /skipped="[0-9]+"/))  { skipped  = substr($0, RSTART+9, RLENGTH-10) }
        t += tests; f += failures; e += errors; s += skipped
    }
    END { printf "%d %d %d %d\n", t, f, e, s }
')

total=$(echo "$summary" | cut -d' ' -f1)
failures=$(echo "$summary" | cut -d' ' -f2)
errors=$(echo "$summary" | cut -d' ' -f3)
skipped=$(echo "$summary" | cut -d' ' -f4)

echo "asserted: $total tests across $count classes, $failures failures, $errors errors, $skipped skipped"

# Name the skipped tests. "2 skipped" is a number; which two is a finding.
if [ "$skipped" -gt 0 ]; then
    find "$REPORTS" -name 'TEST-*.xml' -exec cat {} + \
        | grep -B1 '<skipped' \
        | grep '<testcase' \
        | sed -E 's/.*name="([^"]+)".*classname="([^"]+)".*/  skipped: \2.\1/;s/.*name="([^"]+)".*/  skipped: \1/' \
        || true
fi

failed=0

if [ "$total" -lt "$MIN" ]; then
    echo "::error::only $total tests ran, expected at least $MIN; the suite did not discover"
    failed=1
fi

if [ "$failures" -gt 0 ] || [ "$errors" -gt 0 ]; then
    echo "::error::$failures failures and $errors errors"
    failed=1
fi

if [ "$skipped" -gt 0 ] && [ "$ALLOW_SKIPS" != "--allow-skips" ]; then
    echo "::error::$skipped test(s) skipped. A skipped check has not said anything, and with"
    echo "::error::EVENTIUM_SDK_PARITY_REQUIRED set it should be impossible."
    failed=1
fi

exit "$failed"
