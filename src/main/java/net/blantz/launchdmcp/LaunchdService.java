// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.blantz.launchdmcp.Config.Service;

/**
 * What the tools do. Every service comes from the services file: a label a caller gives is only
 * ever looked up there, and no program is run but launchctl, sudo, id and the operator's own hook,
 * each with words this class puts together itself.
 */
final class LaunchdService {

  static final String LAUNCHCTL = "/bin/launchctl";
  static final String SUDO = "/usr/bin/sudo";
  static final String ID = "/usr/bin/id";

  /** How long a restart waits for the old process to end, in seconds. */
  static final int LEAVE = 60;

  /** What common exit codes mean. */
  private static final Map<String, String> EXITS =
      Map.of(
          "0", "clean",
          "130", "SIGINT",
          "134", "SIGABRT",
          "137", "SIGKILL",
          "139", "SIGSEGV",
          "143", "SIGTERM, asked to stop");

  private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  private final Config config;
  private final Runner runner;
  private final Probe probe;
  private final Processes processes;
  private final Pause pause;
  private final Clock clock;
  private String uid;

  LaunchdService(
      final Config config,
      final Runner runner,
      final Probe probe,
      final Processes processes,
      final Pause pause,
      final Clock clock) {
    this.config = config;
    this.runner = runner;
    this.probe = probe;
    this.processes = processes;
    this.pause = pause;
    this.clock = clock;
  }

  /**
   * What launchd says of a service.
   *
   * @param loaded whether launchd knows it
   * @param target where it was looked for: {@code system/<label>} or {@code gui/<uid>/<label>}
   * @param fields the top-level lines of {@code launchctl print}
   */
  record Status(boolean loaded, String target, Map<String, String> fields) {

    String state() {
      return loaded ? fields.getOrDefault("state", "unknown") : "not loaded";
    }

    /** The running process, 0 when there is none. */
    long pid() {
      final String pid = fields.getOrDefault("pid", "");
      return pid.matches("\\d{1,9}") ? Long.parseLong(pid) : 0;
    }
  }

  /** Every service of the list, one line each. */
  String list() throws IOException {
    final StringBuilder out = new StringBuilder();
    for (final Service service : config.require()) {
      final Status status = status(service);
      out.append(service.label()).append("  ").append(status.state());
      if (status.pid() > 0) {
        out.append("  pid ").append(status.pid()).append(since(status.pid()));
      }
      if (status.loaded()) {
        out.append("  last exit ").append(exit(status)).append("  runs ").append(status.fields().getOrDefault("runs", "?"));
      }
      out.append(service.restart() ? "  restart: on the list" : "").append('\n');
    }
    out.append(
        config.restarts()
            ? "The restart tool is on, for the services marked."
            : config.allowRestart()
                ? "The restart tool is switched on, but no service has restart = yes."
                : "The restart tool is off (LAUNCHD_ALLOW_RESTART is not true).");
    return out.toString();
  }

  /** One service: what launchd says, whether its health address answers, its log files. */
  String detail(final String label) throws IOException {
    final Service service = find(label);
    final Status status = status(service);
    final List<String> out = new ArrayList<>();
    out.add(service.label() + (status.loaded() ? " (" + status.target() + ")" : ""));
    out.add("state: " + status.state());
    if (status.pid() > 0) {
      out.add("pid: " + status.pid() + since(status.pid()));
    }
    if (status.loaded()) {
      out.add("last exit code: " + exit(status));
      for (final String field : List.of("runs", "type", "program", "path", "stdout path", "stderr path")) {
        if (status.fields().containsKey(field)) {
          out.add(field + ": " + status.fields().get(field));
        }
      }
    }
    out.add("health: " + (service.health().isEmpty() ? "no address set" : service.health() + " " + health(service)));
    out.add(service.logs().isEmpty() ? "logs: none set" : "logs:");
    for (final Path log : service.logs()) {
      out.add(
          "  " + log
              + (Files.isRegularFile(log)
                  ? " (" + size(Files.size(log)) + ", changed " + when(Files.getLastModifiedTime(log).toInstant()) + ")"
                  : " (not there)"));
    }
    out.add(
        "restart: "
            + (!service.restart()
                ? "not on the list"
                : config.allowRestart() ? "on the list" : "on the list, but the restart tool is off"));
    return String.join("\n", out);
  }

  /** Recent lines of one of a service's log files. */
  String logs(final String label, final String file, final int lines, final String contains) throws IOException {
    final Service service = find(label);
    if (service.logs().isEmpty()) {
      throw new IllegalArgumentException(
          label + " has no log file in " + config.file() + ": add log = <path> to its section.");
    }
    final Path log =
        file.isEmpty()
            ? service.logs().get(0)
            : service.logs().stream()
                .filter(path -> path.toString().equals(file) || path.getFileName().toString().equals(file))
                .findFirst()
                .orElseThrow(
                    () ->
                        new IllegalArgumentException(
                            "'" + file + "' is not a log file of " + label + ". Its log files: " + service.logs()));
    return Logs.tail(log, lines, contains);
  }

  /**
   * Restarts a service that is on the list and waits until it is back. One at a time.
   *
   * @param dryRun say what would be done, and do none of it
   */
  synchronized String restart(final String label, final boolean dryRun) throws IOException, InterruptedException {
    final Service service = find(label);
    if (!config.allowRestart()) {
      throw new IllegalStateException("The restart tool is off: the server was not started with LAUNCHD_ALLOW_RESTART=true.");
    }
    if (!service.restart()) {
      throw new IllegalArgumentException(
          label + " is not on the restart list: its section in " + config.file() + " does not say restart = yes.");
    }
    final Status before = status(service);
    if (!before.loaded()) {
      throw new IllegalStateException(
          label + " is not loaded in launchd, and this server loads nothing: load it yourself (launchctl bootstrap).");
    }
    final long old = before.pid();
    final String kick = LAUNCHCTL + " kickstart -k " + before.target();
    final List<String> command;
    final String how;
    if (!before.target().startsWith("system/")) {
      command = List.of(LAUNCHCTL, "kickstart", "-k", before.target());
      how = kick;
    } else if (runner.run(List.of(SUDO, "-n", "true")).ok()) {
      command = List.of(SUDO, "-n", LAUNCHCTL, "kickstart", "-k", before.target());
      how = "sudo -n " + kick;
    } else if (old > 0) {
      command = List.of();
      how = "SIGTERM to pid " + old + ", and launchd starts it again if its plist says KeepAlive (there is no sudo without a password for a kickstart)";
    } else {
      command = List.of();
      how = "nothing, it is not running: wait for launchd to start it (KeepAlive)";
    }
    final String until = service.health().isEmpty() ? "launchd reports a new process" : service.health() + " answers";
    if (dryRun) {
      return "Dry run: nothing was touched.\n"
          + label + " is " + before.state() + (old > 0 ? ", pid " + old : "") + ".\n"
          + "A restart would do: " + how + ".\n"
          + "Then it would wait up to " + service.waitSeconds() + " s until " + until + "."
          + (config.hook().isEmpty() ? "" : "\nAnd run the restart hook: " + String.join(" ", hook(service)));
    }
    final List<String> out = new ArrayList<>();
    if (!command.isEmpty()) {
      final Runner.Result result = runner.run(command);
      if (!result.ok()) {
        throw new IOException("launchctl would not restart " + label + " (exit " + result.exit() + "): " + result.output().strip());
      }
    } else if (old > 0 && !processes.terminate(old)) {
      throw new IOException("Could not signal pid " + old + " of " + label + ". Run it yourself: sudo " + kick);
    }
    out.add("Did: " + how + ".");
    if (!config.hook().isEmpty()) {
      out.add("Restart hook: " + ran(hook(service)));
    }
    int left = 0;
    while (old > 0 && processes.alive(old)) {
      if (left++ >= LEAVE) {
        throw new IOException(label + ": the old process (pid " + old + ") is still there after " + LEAVE + " s. Nothing more was done.");
      }
      pause.seconds(1);
    }
    for (int waited = 2; waited <= service.waitSeconds(); waited += 2) {
      pause.seconds(2);
      final Status now = status(service);
      final boolean up =
          service.health().isEmpty() ? now.pid() > 0 && now.pid() != old : answers(service) && now.pid() != old;
      if (up) {
        out.add(label + " is back after " + (left + waited) + " s: " + now.state()
            + (now.pid() > 0 ? ", pid " + now.pid() : "") + "; " + until + ".");
        return String.join("\n", out);
      }
    }
    throw new IOException(
        String.join("\n", out) + "\n" + label + " is not back after " + service.waitSeconds() + " s (waited until " + until
            + "). Look at launchd_service and launchd_logs for why.");
  }

  private Service find(final String label) {
    // Compared with the list as it is: a label that is not on it reaches no command and no file.
    return config.require().stream()
        .filter(service -> service.label().equals(label))
        .findFirst()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "'" + label + "' is not one of the services in " + config.file() + ". They are: "
                        + String.join(", ", config.services().stream().map(Service::label).toList())));
  }

  private Status status(final Service service) throws IOException {
    final List<String> targets =
        switch (service.domain()) {
          case "system" -> List.of("system/" + service.label());
          case "user" -> List.of("gui/" + uid() + "/" + service.label());
          default -> List.of("system/" + service.label(), "gui/" + uid() + "/" + service.label());
        };
    for (final String target : targets) {
      final Runner.Result result = runner.run(List.of(LAUNCHCTL, "print", target));
      if (result.ok()) {
        return new Status(true, target, fields(result.output()));
      }
    }
    return new Status(false, targets.get(0), Map.of());
  }

  /** The lines {@code name = value} at the top level of what {@code launchctl print} prints. */
  static Map<String, String> fields(final String printed) {
    final Map<String, String> fields = new LinkedHashMap<>();
    for (final String line : printed.split("\n")) {
      final int equals = line.indexOf(" = ");
      if (line.startsWith("\t") && !line.startsWith("\t\t") && !line.endsWith("{") && equals > 1) {
        fields.putIfAbsent(line.substring(1, equals).strip(), line.substring(equals + 3).strip());
      }
    }
    return fields;
  }

  private String uid() throws IOException {
    if (uid == null) {
      final Runner.Result result = runner.run(List.of(ID, "-u"));
      if (!result.ok() || !result.output().strip().matches("\\d+")) {
        throw new IOException("Could not learn this account's number from " + ID + " -u: " + result.output().strip());
      }
      uid = result.output().strip();
    }
    return uid;
  }

  private static String exit(final Status status) {
    final String code = status.fields().getOrDefault("last exit code", "none recorded");
    return EXITS.containsKey(code) ? code + " (" + EXITS.get(code) + ")" : code;
  }

  private String since(final long pid) {
    final Optional<Instant> started = processes.started(pid);
    return started.map(at -> ", started " + when(at) + " (up " + lasting(Duration.between(at, clock.instant())) + ")").orElse("");
  }

  private String when(final Instant at) {
    return WHEN.format(at.atZone(clock.getZone()).truncatedTo(ChronoUnit.MINUTES));
  }

  static String lasting(final Duration time) {
    if (time.toDays() > 0) {
      return time.toDays() + "d " + time.toHoursPart() + "h";
    }
    return time.toHours() > 0 ? time.toHours() + "h " + time.toMinutesPart() + "m" : Math.max(0, time.toMinutes()) + "m";
  }

  static String size(final long bytes) {
    if (bytes >= 1 << 20) {
      return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (double) (1 << 20));
    }
    return bytes >= 1024 ? bytes / 1024 + " KB" : bytes + " bytes";
  }

  private boolean answers(final Service service) {
    try {
      return probe.status(service.health()) < 400;
    } catch (IOException e) {
      return false;
    }
  }

  private String health(final Service service) {
    try {
      final int status = probe.status(service.health());
      return "answered " + status + (status < 400 ? "" : ", which is not well");
    } catch (IOException e) {
      return "did not answer (" + e.getMessage() + ")";
    }
  }

  private List<String> hook(final Service service) {
    return config.hook().stream()
        .map(word -> word.replace("{label}", service.label()).replace("{name}", service.name()))
        .toList();
  }

  private String ran(final List<String> command) {
    try {
      final Runner.Result result = runner.run(command);
      return result.ok() ? "ran" : "failed (exit " + result.exit() + "): " + result.output().strip();
    } catch (IOException e) {
      return "failed: " + e.getMessage();
    }
  }
}
