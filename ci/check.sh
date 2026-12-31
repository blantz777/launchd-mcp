#!/bin/bash
# SPDX-License-Identifier: Apache-2.0
# Copyright (C) 2026 Brian Lantz

# What CI runs for a commit, from a checkout of that commit: every test with the coverage gate,
# then the single jar, which must start, name itself and list its tools on stdio. Works from a
# bare environment (a service's, say): it finds a JDK itself. No launchd service is touched: the
# tests bring their own stand-ins, and the jar is started with a services file that names none.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ -z ${JAVA_HOME:-} && -d $HOME/.sdkman/candidates/java/current ]]; then
  export JAVA_HOME=$HOME/.sdkman/candidates/java/current
fi
[[ -n ${JAVA_HOME:-} ]] && PATH=$JAVA_HOME/bin:$PATH
export PATH=$PATH:/opt/homebrew/bin:/usr/local/bin
# No Gradle daemon: one started here must not outlive the job or serve anyone's own builds.
export GRADLE_OPTS="-Dorg.gradle.daemon=false ${GRADLE_OPTS:-}"

command -v java >/dev/null || { echo "check: no java found (set JAVA_HOME)" >&2; exit 1; }
echo "check: $(git rev-parse --short HEAD 2>/dev/null || echo 'no git') with java $(java -version 2>&1 | head -1 | cut -d'"' -f2)"

./gradlew --console=plain clean check shadowJar

jar=
for candidate in build/libs/launchd-mcp-*.jar; do
  [[ $candidate == *-thin.jar ]] || jar=$candidate
done
[[ -n $jar ]] || { echo "check: no jar was built" >&2; exit 1; }
# The jar must answer on its own, with nothing else on the classpath, and without the restart
# tool when it was not switched on.
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
printf '[net.example.none]\nrestart = yes\n' >"$scratch/services.conf"
chmod 600 "$scratch/services.conf"
ask() {
  printf '%s\n' \
    '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"check","version":"0"}}}' \
    '{"jsonrpc":"2.0","method":"notifications/initialized"}' \
    '{"jsonrpc":"2.0","id":2,"method":"tools/list"}' \
    | { cat; sleep 2; } | LAUNCHD_MCP_CONFIG=$scratch/services.conf java -jar "$jar" 2>/dev/null
}
answer=$(ask)
case $answer in
  *'"name":"launchd-mcp"'*'"launchd_services"'*) ;;
  *) echo "check: $jar did not answer: ${answer:0:300}" >&2; exit 1 ;;
esac
case $answer in
  *launchd_restart*) echo "check: the restart tool is listed without LAUNCHD_ALLOW_RESTART" >&2; exit 1 ;;
esac
answer=$(LAUNCHD_ALLOW_RESTART=true ask)
case $answer in
  *'"launchd_restart"'*) echo "check: $jar starts, answers, and has the restart tool only when switched on" ;;
  *) echo "check: no restart tool with LAUNCHD_ALLOW_RESTART=true: ${answer:0:300}" >&2; exit 1 ;;
esac
