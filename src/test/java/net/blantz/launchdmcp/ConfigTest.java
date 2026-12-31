// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigTest {

  private static final Path HOME = Path.of("/Users/op");
  private static final Path FILE = Path.of("/etc/services.conf");

  private static Config parse(final String text) {
    return Config.parse(FILE, text.lines().toList(), HOME, true);
  }

  @Test
  void readsEverySettingOfEverySection() {
    final Config config =
        parse(
            """
            # the cluster's services
            restart-hook = /usr/bin/python3  /ops/event.py restart service={name}

            [net.example.spock]
              domain = system
            health = http://localhost:8083/health
            log = ~/ai-env/spock/logs/spock.log
            log = /var/log/../log/spock-launchd.log
            restart = yes
            wait = 60

            [ agent_2 ]
            domain = user
            health = https://localhost/x?a=b
            restart = no
            """);
    assertThat(config.file()).isEqualTo(FILE);
    assertThat(config.problem()).isEmpty();
    assertThat(config.hook()).containsExactly("/usr/bin/python3", "/ops/event.py", "restart", "service={name}");
    assertThat(config.services()).hasSize(2);
    final Config.Service spock = config.services().get(0);
    assertThat(spock.label()).isEqualTo("net.example.spock");
    assertThat(spock.name()).isEqualTo("spock");
    assertThat(spock.domain()).isEqualTo("system");
    assertThat(spock.health()).isEqualTo("http://localhost:8083/health");
    assertThat(spock.logs())
        .containsExactly(Path.of("/Users/op/ai-env/spock/logs/spock.log"), Path.of("/var/log/spock-launchd.log"));
    assertThat(spock.restart()).isTrue();
    assertThat(spock.waitSeconds()).isEqualTo(60);
    final Config.Service agent = config.services().get(1);
    assertThat(agent.label()).isEqualTo("agent_2");
    assertThat(agent.name()).isEqualTo("agent_2");
    assertThat(agent.domain()).isEqualTo("user");
    assertThat(agent.health()).isEqualTo("https://localhost/x?a=b");
    assertThat(agent.logs()).isEmpty();
    assertThat(agent.restart()).isFalse();
    assertThat(agent.waitSeconds()).isEqualTo(Config.WAIT);
    assertThat(config.require()).isSameAs(config.services());
  }

  @Test
  void aBareSectionIsAServiceThatMayOnlyBeLookedAt() {
    final Config config = parse("[a]\nrestart = true\n[b]\nrestart = false\nwait = 5\n[c]\nwait = 900");
    assertThat(config.services()).extracting(Config.Service::restart).containsExactly(true, false, false);
    assertThat(config.services()).extracting(Config.Service::waitSeconds).containsExactly(180, 5, 900);
    assertThat(config.services().get(0).domain()).isEmpty();
    assertThat(config.services().get(0).health()).isEmpty();
    assertThat(config.hook()).isEmpty();
    assertThat(parse("restart-hook =\n[a]").hook()).isEmpty();
  }

  @Test
  void theRestartToolNeedsBothTheSwitchAndAListedService() {
    assertThat(Config.parse(FILE, List.of("[a]", "restart = yes"), HOME, true).restarts()).isTrue();
    assertThat(Config.parse(FILE, List.of("[a]", "restart = yes"), HOME, false).restarts()).isFalse();
    assertThat(Config.parse(FILE, List.of("[a]"), HOME, true).restarts()).isFalse();
  }

  @Test
  void aLabelIsNeverAPathOrACommand() {
    for (final String label : List.of("[../../etc/x]", "[/Library/LaunchDaemons/a.plist]", "[a b]", "[a;rm]", "[]", "[-a]", "[a", "[" + "a".repeat(201) + "]")) {
      assertThatThrownBy(() -> parse("[ok]\n" + label))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("/etc/services.conf line 2: '" + label + "' is not a launchd label in square brackets");
    }
    assertThat(parse("[" + "a".repeat(200) + "]").services()).hasSize(1);
  }

  @Test
  void saysWhichLineIsWrongAndWhy() {
    assertWrong("[a]\n[b]\n[a]", "line 3: a is there twice");
    assertWrong("[a]\nrestart", "line 2: 'restart' is not key = value");
    assertWrong("[a]\n= yes", "line 2: '= yes' is not key = value");
    assertWrong("health = http://x\n[a]", "line 1: 'health' is set before any [label]; only restart-hook may be");
    assertWrong("[a]\ncommand = rm", "line 2: 'command' is not a setting (domain, health, log, restart, wait)");
    assertWrong("[a]\nrestart-hook = x", "line 2: 'restart-hook' is not a setting (domain, health, log, restart, wait)");
    assertWrong("[a]\ndomain = gui/501", "line 2: domain is system or user, not 'gui/501'");
    assertWrong("[a]\nhealth = file:///etc/passwd", "line 2: health is an http or https address, not 'file:///etc/passwd'");
    assertWrong("[a]\nlog = logs/a.log", "line 2: log is a full path (or starts with ~/), not 'logs/a.log'");
    assertWrong("[a]\nrestart = maybe", "line 2: restart is yes or no, not 'maybe'");
    assertWrong("[a]\nwait = soon", "line 2: wait is 5 to 900 seconds, not 'soon'");
    assertWrong("[a]\nwait = 4", "line 2: wait is 5 to 900 seconds, not '4'");
    assertWrong("[a]\nwait = 901", "line 2: wait is 5 to 900 seconds, not '901'");
    assertThatThrownBy(() -> parse("# nothing\n\nrestart-hook = x"))
        .hasMessage("/etc/services.conf names no service: add a [label] section for each.");
  }

  private static void assertWrong(final String text, final String message) {
    assertThatThrownBy(() -> parse(text)).isInstanceOf(IllegalArgumentException.class).hasMessage("/etc/services.conf " + message);
  }

  @Test
  void readsTheFileTheEnvironmentNames(@TempDir final Path dir) throws IOException {
    final Path file = Files.writeString(dir.resolve("s.conf"), "[a]\nrestart = yes\n");
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
    final Config config = Config.from(Map.of("LAUNCHD_MCP_CONFIG", " " + file + " ", "LAUNCHD_ALLOW_RESTART", " true "), HOME);
    assertThat(config.problem()).isEmpty();
    assertThat(config.file()).isEqualTo(file);
    assertThat(config.allowRestart()).isTrue();
    assertThat(config.restarts()).isTrue();
    assertThat(Config.from(Map.of("LAUNCHD_MCP_CONFIG", file.toString()), HOME).allowRestart()).isFalse();
  }

  @Test
  void withoutANameTheFileIsUnderTheHomeFolder(@TempDir final Path home) throws IOException {
    final Config none = Config.from(Map.of(), home);
    assertThat(none.file()).isEqualTo(home.resolve(".config/launchd-mcp/services.conf"));
    assertThat(none.services()).isEmpty();
    assertThat(none.problem()).startsWith("There is no services file at " + none.file() + ".");
    assertThatThrownBy(none::require).isInstanceOf(IllegalStateException.class).hasMessage(none.problem());
    Files.createDirectories(none.file().getParent());
    Files.writeString(none.file(), "[a]\nlog = ~/a.log\n");
    assertThat(Config.from(Map.of(), home).services().get(0).logs()).containsExactly(home.resolve("a.log"));
  }

  @Test
  void aFileOthersCanChangeIsRefused(@TempDir final Path dir) throws IOException {
    final Path file = Files.writeString(dir.resolve("s.conf"), "[a]\n");
    for (final String mode : List.of("rw-rw-r--", "rw-r--rw-")) {
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode));
      final Config config = Config.from(Map.of("LAUNCHD_MCP_CONFIG", file.toString(), "LAUNCHD_ALLOW_RESTART", "true"), HOME);
      assertThat(config.problem()).isEqualTo(file + " can be changed by other accounts (" + mode + "), and it decides what may be restarted: chmod go-w it.");
      assertThat(config.services()).isEmpty();
      assertThat(config.restarts()).isFalse();
    }
  }

  @Test
  void aFileThatCannotBeReadOrIsWrongLeavesNoService(@TempDir final Path dir) throws IOException {
    assertThat(Config.from(Map.of("LAUNCHD_MCP_CONFIG", dir.toString()), HOME).problem())
        .startsWith("The services file " + dir + " could not be read: ");
    final Path file = Files.writeString(dir.resolve("s.conf"), "[a]\nplist = /x\n");
    assertThat(Config.from(Map.of("LAUNCHD_MCP_CONFIG", file.toString()), HOME).problem())
        .isEqualTo(file + " line 2: 'plist' is not a setting (domain, health, log, restart, wait)");
  }
}
