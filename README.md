<!-- SPDX-License-Identifier: Apache-2.0 -->
# launchd-mcp

![launchd-mcp: launchd_services, launchd_service, launchd_logs, launchd_restart](docs/banner.svg)

An MCP server for launchd services on a Mac (cluster-build#83): an assistant sees the state of
the services you list, reads their logs and, only where you allow it, restarts one and waits
until it is back. It is one jar, started by an MCP client on stdin and stdout (over ssh for
another Mac).

launchctl can start any program, so the server is built around a list. The services are fixed
in a file of yours. No tool takes a plist path, a command, or a label that is not in that file.

## Quick start

Java 17 or later must be on the Mac (`java -version`).

1. Get `launchd-mcp.jar` from the [releases page](https://github.com/blantz777/launchd-mcp/releases),
   or build it (`./gradlew shadowJar`, then `build/libs/launchd-mcp-<version>.jar`).

2. Write the services file, `~/.config/launchd-mcp/services.conf`, and keep it yours alone:

   ```ini
   [net.example.api]
   health = http://localhost:8080/health
   log = ~/services/api/logs/api.log

   [net.example.worker]
   log = ~/services/worker/worker.log
   ```

   ```bash
   chmod 600 ~/.config/launchd-mcp/services.conf
   ```

3. See that it reads the file and finds the services:

   ```bash
   java -jar launchd-mcp.jar check
   ```

4. Tell your MCP client to start it. In Claude Code:

   ```bash
   claude mcp add launchd -- java -jar /path/to/launchd-mcp.jar
   ```

   For another Mac, start it there over ssh: `claude mcp add launchd-mini -- ssh mini java -jar launchd-mcp.jar`.

## Tools

| Tool | What it answers |
|---|---|
| `launchd_services` | Every listed service on one line: state, pid, when it started, last exit code, how often launchd has started it, whether it is on the restart list |
| `launchd_service` | One service in full: what launchd says of it, whether its health address answers now, its log files with size and age |
| `launchd_logs` | The last lines of one of the service's listed log files (`lines`, 50 by default and 500 at most; `contains` to filter; `file` to pick another of its logs) |
| `launchd_restart` | Restarts one service on the restart list and waits until it is back; `dry_run` says what would be done and touches nothing. Only there when switched on |

## The services file

`~/.config/launchd-mcp/services.conf`, or the file `LAUNCHD_MCP_CONFIG` names. One section per
service, the launchd label in square brackets. Lines that start with `#` are comments.

| Setting | Meaning |
|---|---|
| `domain` | `system` for a daemon (`/Library/LaunchDaemons`), `user` for a login agent. Left out, the service is looked for in both |
| `health` | An http or https address that answers when the service is up. A status under 400 counts as up |
| `log` | A log file that may be read, as a full path or starting with `~/`. Repeat the line for more; the first is the default |
| `restart` | `yes` puts the service on the restart list. Default `no` |
| `wait` | How long a restart waits for the service to come back, 5 to 900 seconds. Default 180 |

Before the first section, one more line may be set:

```ini
restart-hook = /usr/bin/logger restarted {label}
```

The hook is a program run after each restart, with `{label}` and `{name}` (the label's last
part) filled in. It is run without a shell, and a hook that fails does not fail the restart.

The server refuses a services file that other accounts can write (`chmod go-w` it), reads it
once when it starts, and with a mistake in the file every tool answers with the line and what is
wrong with it.

## Restarts

The restart tool exists only when both hold: the server was started with
`LAUNCHD_ALLOW_RESTART=true`, and the service's section says `restart = yes`.

```bash
claude mcp add launchd -e LAUNCHD_ALLOW_RESTART=true -- java -jar /path/to/launchd-mcp.jar
```

What a restart does:

1. A login agent is restarted with `launchctl kickstart -k gui/<uid>/<label>`.
2. A system daemon is restarted with `sudo -n launchctl kickstart -k system/<label>` when sudo
   needs no password. Otherwise the process launchd reports is sent SIGTERM, and launchd starts
   it again if the plist says `KeepAlive`. A daemon that runs as another account cannot be
   signalled, and the tool says so.
3. The hook runs, if there is one.
4. The tool waits up to 60 seconds for the old process to end, then until the health address
   answers and launchd reports another process. Without a health address it waits for the new
   process alone.

A service that launchd does not know is not loaded by this server: `launchctl bootstrap` takes a
plist path, and the server never handles one. One restart runs at a time.

The tool's description tells the assistant to restart a service only when the user asked for
that restart in the conversation. That is a request to the assistant, not a lock: the lock is
the restart list and the switch.

## What it does not do

- Load, unload, enable or disable a service, or edit a plist.
- Read a file that is not a listed log of a listed service.
- Hide what is in a log. Lines come as the service wrote them, without control characters and
  cut at 2,000 characters, and only the last 2 MB of a file is searched. Do not list a log that
  holds secrets.
- Anything on Linux: systemd and containers need a server of their own.

`launchctl print`, which the state comes from, is documented by Apple as not meant for programs
to read. The server reads only its plainest lines (state, pid, last exit code, runs, program,
paths), and a line it does not find is left out of the answer.

## Building

```bash
./gradlew check        # the tests, with a 95% coverage gate on lines and branches
./gradlew shadowJar    # build/libs/launchd-mcp-<version>.jar
ci/check.sh            # what CI runs: both, then the jar must start and list its tools
```

The tests touch no launchd service: launchctl, the network and the processes are stand-ins.

## Licence

Apache-2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE).
