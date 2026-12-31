// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What the operator sets: the services file, which names every service this server may look at, and
 * the switch for the restart tool. Nothing a tool is given can add to it.
 *
 * @param file the services file ({@code LAUNCHD_MCP_CONFIG}, or {@code
 *     ~/.config/launchd-mcp/services.conf})
 * @param services the services, in the file's order
 * @param hook a program run after each restart, as words; empty for none ({@code restart-hook})
 * @param allowRestart whether the restart tool exists at all ({@code LAUNCHD_ALLOW_RESTART=true})
 * @param problem why the file could not be used; empty when it could
 */
record Config(Path file, List<Service> services, List<String> hook, boolean allowRestart, String problem) {

  /** Where the services file is when {@code LAUNCHD_MCP_CONFIG} does not say, under the home folder. */
  static final String DEFAULT = ".config/launchd-mcp/services.conf";

  /** A launchd label: letters, digits, dots, dashes and underscores. Never a path. */
  static final Pattern LABEL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,199}");

  /** The longest a restart waits for a service when its section does not say, in seconds. */
  static final int WAIT = 180;

  /**
   * One service of the list.
   *
   * @param label its launchd label
   * @param domain {@code system} for a daemon, {@code user} for a login agent, empty to look in both
   * @param health an address that answers when the service is up; empty for none
   * @param logs the log files that may be read, the first one the default
   * @param restart whether the restart tool may restart it
   * @param waitSeconds how long a restart waits for it to come back, in seconds
   */
  record Service(String label, String domain, String health, List<Path> logs, boolean restart, int waitSeconds) {

    /** The label's last part: {@code spock} for {@code net.example.spock}. */
    String name() {
      return label.substring(label.lastIndexOf('.') + 1);
    }
  }

  /** Whether any service may be restarted and the tool is switched on. */
  boolean restarts() {
    return allowRestart && services.stream().anyMatch(Service::restart);
  }

  /**
   * Reads the services file the environment names.
   *
   * @return the settings; when the file can't be used, ones with no service and the reason
   */
  static Config from(final Map<String, String> env, final Path home) {
    final String set = env.getOrDefault("LAUNCHD_MCP_CONFIG", "").trim();
    final Path file = set.isEmpty() ? home.resolve(DEFAULT) : Path.of(set).toAbsolutePath().normalize();
    final boolean allow = Boolean.parseBoolean(env.getOrDefault("LAUNCHD_ALLOW_RESTART", "").trim());
    String problem;
    try {
      final Set<PosixFilePermission> mode = Files.getPosixFilePermissions(file);
      if (mode.contains(PosixFilePermission.GROUP_WRITE) || mode.contains(PosixFilePermission.OTHERS_WRITE)) {
        throw new IllegalArgumentException(
            file + " can be changed by other accounts (" + PosixFilePermissions.toString(mode)
                + "), and it decides what may be restarted: chmod go-w it.");
      }
      return parse(file, Files.readAllLines(file), home, allow);
    } catch (NoSuchFileException e) {
      problem = "There is no services file at " + file + ". Create it (the README shows one) or set LAUNCHD_MCP_CONFIG.";
    } catch (IOException e) {
      problem = "The services file " + file + " could not be read: " + e;
    } catch (IllegalArgumentException e) {
      problem = e.getMessage();
    }
    return new Config(file, List.of(), List.of(), allow, problem);
  }

  /** The services, or the reason there are none. */
  List<Service> require() {
    if (!problem.isEmpty()) {
      throw new IllegalStateException(problem);
    }
    return services;
  }

  static Config parse(final Path file, final List<String> lines, final Path home, final boolean allow) {
    final Map<String, Section> sections = new LinkedHashMap<>();
    List<String> hook = List.of();
    Section current = null;
    for (int i = 0; i < lines.size(); i++) {
      final String line = lines.get(i).strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      try {
        if (line.startsWith("[")) {
          final String label = line.endsWith("]") ? line.substring(1, line.length() - 1).strip() : "";
          if (!LABEL.matcher(label).matches()) {
            throw new IllegalArgumentException("'" + line + "' is not a launchd label in square brackets");
          }
          current = new Section();
          if (sections.put(label, current) != null) {
            throw new IllegalArgumentException(label + " is there twice");
          }
          continue;
        }
        final int equals = line.indexOf('=');
        if (equals < 1) {
          throw new IllegalArgumentException("'" + line + "' is not key = value");
        }
        final String key = line.substring(0, equals).strip();
        final String value = line.substring(equals + 1).strip();
        if (current != null) {
          current.set(key, value, home);
        } else if ("restart-hook".equals(key)) {
          hook = value.isEmpty() ? List.of() : List.of(value.split("\\s+"));
        } else {
          throw new IllegalArgumentException("'" + key + "' is set before any [label]; only restart-hook may be");
        }
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException(file + " line " + (i + 1) + ": " + e.getMessage(), e);
      }
    }
    if (sections.isEmpty()) {
      throw new IllegalArgumentException(file + " names no service: add a [label] section for each.");
    }
    final List<Service> services = new ArrayList<>();
    sections.forEach(
        (label, s) -> services.add(new Service(label, s.domain, s.health, List.copyOf(s.logs), s.restart, s.wait)));
    return new Config(file, List.copyOf(services), hook, allow, "");
  }

  /** A section of the file while it is read. */
  private static final class Section {
    private String domain = "";
    private String health = "";
    private final List<Path> logs = new ArrayList<>();
    private boolean restart;
    private int wait = WAIT;

    void set(final String key, final String value, final Path home) {
      switch (key) {
        case "domain" -> {
          if (!"system".equals(value) && !"user".equals(value)) {
            throw new IllegalArgumentException("domain is system or user, not '" + value + "'");
          }
          domain = value;
        }
        case "health" -> {
          if (!value.startsWith("http://") && !value.startsWith("https://")) {
            throw new IllegalArgumentException("health is an http or https address, not '" + value + "'");
          }
          health = value;
        }
        case "log" -> {
          final Path path = value.startsWith("~/") ? home.resolve(value.substring(2)) : Path.of(value);
          if (!path.isAbsolute()) {
            throw new IllegalArgumentException("log is a full path (or starts with ~/), not '" + value + "'");
          }
          logs.add(path.normalize());
        }
        case "restart" -> {
          if (!Set.of("yes", "no", "true", "false").contains(value)) {
            throw new IllegalArgumentException("restart is yes or no, not '" + value + "'");
          }
          restart = "yes".equals(value) || "true".equals(value);
        }
        case "wait" -> {
          if (!value.matches("\\d{1,3}") || Integer.parseInt(value) < 5 || Integer.parseInt(value) > 900) {
            throw new IllegalArgumentException("wait is 5 to 900 seconds, not '" + value + "'");
          }
          wait = Integer.parseInt(value);
        }
        default ->
            throw new IllegalArgumentException(
                "'" + key + "' is not a setting (domain, health, log, restart, wait)");
      }
    }
  }
}
