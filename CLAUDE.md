<!-- SPDX-License-Identifier: Apache-2.0 -->
# launchd-mcp

MCP server for a fixed list of launchd services (cluster-build#83). One self-contained jar over
stdio, plain Java 17 bytecode with the official MCP Java SDK, on apache-mcp's pattern: no
Spring, no build-logic, none of our libraries. Apache-2.0; new files get
`SPDX-License-Identifier: Apache-2.0`.

- `./gradlew check` runs the tests with the 95% line and branch gate; `ci/check.sh` is what CI runs.
- The rule the code keeps: a label from a caller is only compared with the services file
  (`LaunchdService.find`). Never add a tool argument that is a path, a command or a domain.
- Tests never run launchctl. `Fakes` stands in for it, the network, the processes and the pauses.
- To try a real restart, load a throwaway agent of your own from a scratch plist
  (`launchctl bootstrap gui/$(id -u) <plist>`), restart that, and `bootout` it afterwards. Never
  try it on a cluster service unless the user asked for that restart.
- defiant's services file is `~/.config/launchd-mcp/services.conf` (not in this repo).
