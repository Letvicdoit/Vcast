#!/usr/bin/env bash
# Builds the OBS plugin's real DLNA sender (src/dlna.cpp, http-client.cpp, net-util.cpp) into a
# small harness and runs it against Vcast TV's renderer (android/tv, run on the JVM through the
# ObsSenderInteropTest unit test). Needs g++ and an Android SDK for Gradle; binds UDP 1900.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
out="${TMPDIR:-/tmp}/vcast-tv-interop"
mkdir -p "${out}"
g++ -std=c++17 -O1 -pthread -I"${root}/tests/tv" -I"${root}/src" \
  "${root}/tests/tv/dlna-sender-harness.cpp" "${root}/src/dlna.cpp" "${root}/src/http-client.cpp" "${root}/src/net-util.cpp" \
  -o "${out}/dlna-sender-harness"
cd "${root}/android"
VCAST_DLNA_HARNESS="${out}/dlna-sender-harness" ./gradlew --no-daemon -q :tv:testDebugUnitTest \
  --tests 'com.vcast.tv.dlna.ObsSenderInteropTest' --rerun-tasks
grep -h -o 'tests="[0-9]*" skipped="[0-9]*" failures="[0-9]*" errors="[0-9]*"' \
  tv/build/test-results/testDebugUnitTest/TEST-com.vcast.tv.dlna.ObsSenderInteropTest.xml
cat tv/build/test-results/testDebugUnitTest/TEST-com.vcast.tv.dlna.ObsSenderInteropTest.xml | sed -n '/<system-out>/,/<\/system-out>/p'
