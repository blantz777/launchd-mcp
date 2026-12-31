// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Stand-ins for launchctl, the network, the processes and the clock. Nothing real is touched. */
final class Fakes implements Runner, Probe, Processes, Pause {

  static final Path FILE = Path.of("/etc/services.conf");
  static final Clock NOON = Clock.fixed(Instant.parse("2026-12-31T12:00:00Z"), ZoneOffset.UTC);

  /** Every command run, as one line each. */
  final List<String> ran = new ArrayList<>();
  /** What each command answers: in turn, the last one for good. Others are launchctl's "no such service". */
  final Map<String, List<Result>> answers = new HashMap<>();
  /** What the health address answers, in turn, the last one for good: a status, or -1 for no answer. */
  final List<Integer> health = new ArrayList<>(List.of(200));
  final List<String> probed = new ArrayList<>();
  final Map<Long, Instant> started = new HashMap<>();
  /** How many looks a pid stays alive for. */
  final Map<Long, Integer> alive = new HashMap<>();
  final Set<Long> unsignalled = new HashSet<>();
  final List<Long> terminated = new ArrayList<>();
  int paused;

  Fakes answer(final String command, final int exit, final String output) {
    answers.computeIfAbsent(command, c -> new ArrayList<>()).add(new Result(exit, output));
    return this;
  }

  LaunchdService service(final boolean allow, final String file) {
    return new LaunchdService(Config.parse(FILE, file.lines().toList(), Path.of("/Users/op"), allow), this, this, this, this, NOON);
  }

  /** What {@code launchctl print} prints for a service, cut down. */
  static String printed(final String state, final String pid, final String exit) {
    return "system/x = {\n\tactive count = 1\n\tpath = /Library/LaunchDaemons/x.plist\n\ttype = LaunchDaemon\n"
        + (state.isEmpty() ? "" : "\tstate = " + state + "\n")
        + "\n\tprogram = /bin/bash\n\targuments = {\n\t\t/bin/bash\n\t\tpid = 1\n\t}\n\tstdout path = /tmp/out.log\n"
        + "\tenvironment = {\n\t\tPATH => /usr/bin\n\t}\n\truns = 2\n\tno equals here\n"
        + (pid.isEmpty() ? "" : "\tpid = " + pid + "\n")
        + (exit.isEmpty() ? "" : "\tlast exit code = " + exit + "\n")
        + "state = top\n}\n";
  }

  @Override
  public Result run(final List<String> command) throws IOException {
    final String line = String.join(" ", command);
    ran.add(line);
    if (line.startsWith("/boom")) {
      throw new IOException("Could not start '/boom'.");
    }
    final List<Result> scripted = answers.get(line);
    if (scripted == null) {
      return new Result(113, "Could not find service");
    }
    return scripted.size() > 1 ? scripted.remove(0) : scripted.get(0);
  }

  @Override
  public int status(final String url) throws IOException {
    probed.add(url);
    final int status = health.size() > 1 ? health.remove(0) : health.get(0);
    if (status < 0) {
      throw new IOException("Connection refused");
    }
    return status;
  }

  @Override
  public Optional<Instant> started(final long pid) {
    return Optional.ofNullable(started.get(pid));
  }

  @Override
  public boolean alive(final long pid) {
    return alive.merge(pid, -1, Integer::sum) >= 0;
  }

  @Override
  public boolean terminate(final long pid) {
    terminated.add(pid);
    return !unsignalled.contains(pid);
  }

  @Override
  public void seconds(final int seconds) {
    paused += seconds;
  }
}
