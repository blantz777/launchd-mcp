// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import static net.blantz.launchdmcp.Fakes.printed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LaunchdServiceTest {

  private static final String PRINT = "/bin/launchctl print ";
  private static final String SUDO_TRUE = "/usr/bin/sudo -n true";

  private final Fakes fakes = new Fakes();

  @Test
  void listsEveryServiceWithWhatLaunchdSays() throws IOException {
    fakes.answer("/usr/bin/id -u", 0, "501\n")
        .answer(PRINT + "system/d.one", 0, printed("running", "100", "143"))
        .answer(PRINT + "gui/501/a.two", 0, printed("not running", "", "(never exited)"))
        .answer(PRINT + "gui/501/a.three", 0, printed("", "x1", "").replace("\truns = 2\n", ""));
    fakes.started.put(100L, Instant.parse("2026-12-30T08:30:59Z"));
    final LaunchdService service =
        fakes.service(true, "[d.one]\ndomain = system\nrestart = yes\n[a.two]\ndomain = user\n[a.three]\n[gone]\ndomain = system");
    assertThat(service.list())
        .isEqualTo(
            """
            d.one  running  pid 100, started 2026-12-30 08:30 (up 1d 3h)  last exit 143 (SIGTERM, asked to stop)  runs 2  restart: on the list
            a.two  not running  last exit (never exited)  runs 2
            a.three  unknown  last exit none recorded  runs ?
            gone  not loaded
            The restart tool is on, for the services marked.""");
    // The account's number is asked for once; a service with no domain is looked for in both.
    assertThat(fakes.ran)
        .containsExactly(
            PRINT + "system/d.one", "/usr/bin/id -u", PRINT + "gui/501/a.two", PRINT + "system/a.three",
            PRINT + "gui/501/a.three", PRINT + "system/gone");
  }

  @Test
  void theListSaysWhetherTheRestartToolIsThere() throws IOException {
    assertThat(fakes.service(false, "[a]\ndomain = system\nrestart = yes").list())
        .isEqualTo("a  not loaded  restart: on the list\nThe restart tool is off (LAUNCHD_ALLOW_RESTART is not true).");
    assertThat(fakes.service(true, "[a]\ndomain = system").list())
        .isEqualTo("a  not loaded\nThe restart tool is switched on, but no service has restart = yes.");
  }

  @Test
  void aServiceWithoutItsAccountNumberFails() {
    fakes.answer("/usr/bin/id -u", 1, "id: no\n");
    assertThatThrownBy(() -> fakes.service(false, "[a]").list())
        .isInstanceOf(IOException.class)
        .hasMessage("Could not learn this account's number from /usr/bin/id -u: id: no");
    final Fakes odd = new Fakes().answer("/usr/bin/id -u", 0, "brian\n");
    assertThatThrownBy(() -> odd.service(false, "[a]\ndomain = user").list()).isInstanceOf(IOException.class).hasMessageEndingWith(": brian");
  }

  @Test
  void aServiceInFull(@TempDir final Path dir) throws IOException {
    final Path log = Files.writeString(dir.resolve("a.log"), "x".repeat(2048));
    Files.setLastModifiedTime(log, FileTime.from(Instant.parse("2026-12-31T11:58:30Z")));
    fakes.answer(PRINT + "system/d.one", 0, printed("running", "100", "0"));
    fakes.started.put(100L, Instant.parse("2026-12-31T11:15:00Z"));
    final LaunchdService service =
        fakes.service(false, "[d.one]\ndomain = system\nhealth = http://h/up\nlog = " + log + "\nlog = /none/b.log\nrestart = yes\n[plain]\ndomain = system");
    assertThat(service.detail("d.one"))
        .isEqualTo(
            """
            d.one (system/d.one)
            state: running
            pid: 100, started 2026-12-31 11:15 (up 45m)
            last exit code: 0 (clean)
            runs: 2
            type: LaunchDaemon
            program: /bin/bash
            path: /Library/LaunchDaemons/x.plist
            stdout path: /tmp/out.log
            health: http://h/up answered 200
            logs:
              %s (2 KB, changed 2026-12-31 11:58)
              /none/b.log (not there)
            restart: on the list, but the restart tool is off"""
                .formatted(log));
    assertThat(fakes.probed).containsExactly("http://h/up");
    fakes.health.set(0, 503);
    assertThat(service.detail("d.one")).contains("health: http://h/up answered 503, which is not well\n");
    fakes.health.set(0, 399);
    assertThat(service.detail("d.one")).contains("health: http://h/up answered 399\n");
    fakes.health.set(0, -1);
    assertThat(service.detail("d.one")).contains("health: http://h/up did not answer (Connection refused)\n");
    assertThat(service.detail("plain"))
        .isEqualTo("plain\nstate: not loaded\nhealth: no address set\nlogs: none set\nrestart: not on the list");
    assertThat(fakes.service(true, "[d.one]\ndomain = system\nrestart = yes").detail("d.one")).endsWith("restart: on the list");
  }

  @Test
  void aLabelThatIsNotOnTheListReachesNothing() {
    final LaunchdService service = fakes.service(true, "[a.one]\nrestart = yes\n[a.two]");
    for (final String label : List.of("com.apple.Finder", "/Library/LaunchDaemons/a.one.plist", "a.one; rm -rf /", "", "A.ONE")) {
      final String message = "'" + label + "' is not one of the services in /etc/services.conf. They are: a.one, a.two";
      assertThatThrownBy(() -> service.detail(label)).isInstanceOf(IllegalArgumentException.class).hasMessage(message);
      assertThatThrownBy(() -> service.logs(label, "", 5, "")).isInstanceOf(IllegalArgumentException.class).hasMessage(message);
      assertThatThrownBy(() -> service.restart(label, false)).isInstanceOf(IllegalArgumentException.class).hasMessage(message);
      assertThatThrownBy(() -> service.restart(label, true)).isInstanceOf(IllegalArgumentException.class).hasMessage(message);
    }
    assertThat(fakes.ran).isEmpty();
    assertThat(fakes.terminated).isEmpty();
  }

  @Test
  void withoutAUsableServicesFileEveryToolSaysWhy() {
    final LaunchdService service =
        new LaunchdService(new Config(Fakes.FILE, List.of(), List.of(), true, "no file"), fakes, fakes, fakes, fakes, Fakes.NOON);
    assertThatThrownBy(service::list).isInstanceOf(IllegalStateException.class).hasMessage("no file");
    assertThatThrownBy(() -> service.detail("a")).hasMessage("no file");
    assertThatThrownBy(() -> service.logs("a", "", 5, "")).hasMessage("no file");
    assertThatThrownBy(() -> service.restart("a", false)).hasMessage("no file");
  }

  @Test
  void readsOnlyTheLogFilesOfTheList(@TempDir final Path dir) throws IOException {
    final Path first = Files.writeString(dir.resolve("a.log"), "one\ntwo\n");
    final Path second = Files.writeString(dir.resolve("b.log"), "three\n");
    final LaunchdService service = fakes.service(false, "[a]\nlog = " + first + "\nlog = " + second + "\n[bare]");
    assertThat(service.logs("a", "", 1, "")).isEqualTo(first + ": 1 line\ntwo");
    assertThat(service.logs("a", "b.log", 5, "")).isEqualTo(second + ": 1 line\nthree");
    assertThat(service.logs("a", second.toString(), 5, "THREE")).isEqualTo(second + ": 1 line with 'THREE'\nthree");
    for (final String other : List.of("/etc/passwd", "../b.log", "passwd", dir.toString())) {
      assertThatThrownBy(() -> service.logs("a", other, 5, ""))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("'" + other + "' is not a log file of a. Its log files: [" + first + ", " + second + "]");
    }
    assertThatThrownBy(() -> service.logs("bare", "", 5, ""))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("bare has no log file in /etc/services.conf: add log = <path> to its section.");
  }

  @Test
  void restartIsRefusedUnlessSwitchedOnListedAndLoaded() {
    assertThatThrownBy(() -> fakes.service(false, "[a]\nrestart = yes").restart("a", false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("The restart tool is off: the server was not started with LAUNCHD_ALLOW_RESTART=true.");
    final LaunchdService service = fakes.service(true, "[a]\ndomain = system\n[b]\ndomain = system\nrestart = yes");
    assertThatThrownBy(() -> service.restart("a", false))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("a is not on the restart list: its section in /etc/services.conf does not say restart = yes.");
    assertThat(fakes.ran).isEmpty();
    assertThatThrownBy(() -> service.restart("b", false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("b is not loaded in launchd, and this server loads nothing: load it yourself (launchctl bootstrap).");
    assertThat(fakes.ran).containsExactly(PRINT + "system/b");
  }

  @Test
  void aDryRunSaysWhatWouldBeDoneAndDoesNone() throws Exception {
    fakes.answer("/usr/bin/id -u", 0, "501")
        .answer(PRINT + "gui/501/net.x.agent", 0, printed("running", "7", ""))
        .answer(PRINT + "system/d", 0, printed("running", "8", ""))
        .answer(PRINT + "system/idle", 0, printed("not running", "", "1"));
    final LaunchdService service =
        fakes.service(
            true,
            "restart-hook = /hook {label} {name}\n[net.x.agent]\nhealth = http://h/up\nrestart = yes\nwait = 30\n"
                + "[d]\nrestart = yes\n[idle]\nrestart = yes");
    assertThat(service.restart("net.x.agent", true))
        .isEqualTo(
            """
            Dry run: nothing was touched.
            net.x.agent is running, pid 7.
            A restart would do: /bin/launchctl kickstart -k gui/501/net.x.agent.
            Then it would wait up to 30 s until http://h/up answers.
            And run the restart hook: /hook net.x.agent agent""");
    assertThat(service.restart("d", true))
        .contains("A restart would do: SIGTERM to pid 8, and launchd starts it again if its plist says KeepAlive")
        .contains("wait up to 180 s until launchd reports a new process.");
    assertThat(service.restart("idle", true))
        .contains("idle is not running.\n")
        .contains("A restart would do: nothing, it is not running: wait for launchd to start it (KeepAlive).");
    fakes.answer(SUDO_TRUE, 0, "");
    assertThat(service.restart("d", true)).contains("A restart would do: sudo -n /bin/launchctl kickstart -k system/d.\n");
    assertThat(fakes.ran).allMatch(line -> line.startsWith(PRINT) || line.equals("/usr/bin/id -u") || line.equals(SUDO_TRUE));
    assertThat(fakes.terminated).isEmpty();
    assertThat(fakes.paused).isZero();
    assertThat(fakes.probed).isEmpty();
    assertThat(fakes.service(true, "[d]\nrestart = yes").restart("d", true)).doesNotContain("hook");
  }

  @Test
  void anAgentIsKickstartedAndWaitedForUntilItsHealthAddressAnswers() throws Exception {
    fakes.answer("/usr/bin/id -u", 0, "501")
        .answer(PRINT + "gui/501/net.x.agent", 0, printed("running", "7", ""))
        .answer(PRINT + "gui/501/net.x.agent", 0, printed("running", "7", ""))
        .answer(PRINT + "gui/501/net.x.agent", 0, printed("running", "7", ""))
        .answer(PRINT + "gui/501/net.x.agent", 0, printed("running", "9", ""))
        .answer("/bin/launchctl kickstart -k gui/501/net.x.agent", 0, "")
        .answer("/hook net.x.agent agent", 0, "");
    fakes.alive.put(7L, 3);
    fakes.health.clear();
    // Refused, then answered by the old process still listed, then an error page, then up.
    fakes.health.addAll(List.of(-1, 200, 500, 200));
    final LaunchdService service =
        fakes.service(true, "restart-hook = /hook {label} {name}\n[net.x.agent]\ndomain = user\nhealth = http://h/up\nrestart = yes");
    assertThat(service.restart("net.x.agent", false))
        .isEqualTo(
            """
            Did: /bin/launchctl kickstart -k gui/501/net.x.agent.
            Restart hook: ran
            net.x.agent is back after 11 s: running, pid 9; http://h/up answers.""");
    assertThat(fakes.ran)
        .containsSubsequence(PRINT + "gui/501/net.x.agent", "/bin/launchctl kickstart -k gui/501/net.x.agent", "/hook net.x.agent agent");
    assertThat(fakes.paused).isEqualTo(11);
    assertThat(fakes.terminated).isEmpty();
  }

  @Test
  void aDaemonIsKickstartedThroughSudoWhenThatNeedsNoPassword() throws Exception {
    fakes.answer(SUDO_TRUE, 0, "")
        .answer(PRINT + "system/d", 0, printed("running", "8", ""))
        .answer(PRINT + "system/d", 0, printed("spawn scheduled", "", ""))
        .answer("/usr/bin/sudo -n /bin/launchctl kickstart -k system/d", 0, "")
        .answer("/hook", 3, "no\n");
    final LaunchdService service = fakes.service(true, "restart-hook = /hook\n[d]\ndomain = system\nhealth = http://h/up\nrestart = yes");
    assertThat(service.restart("d", false))
        .isEqualTo(
            """
            Did: sudo -n /bin/launchctl kickstart -k system/d.
            Restart hook: failed (exit 3): no
            d is back after 2 s: spawn scheduled; http://h/up answers.""");
    final LaunchdService broken = fakes.service(true, "restart-hook = /boom\n[d]\ndomain = system\nrestart = yes\nwait = 5");
    fakes.answers.get(PRINT + "system/d").set(0, new Runner.Result(0, printed("running", "8", "")));
    assertThatThrownBy(() -> broken.restart("d", false))
        .isInstanceOf(IOException.class)
        .hasMessage(
            """
            Did: sudo -n /bin/launchctl kickstart -k system/d.
            Restart hook: failed: Could not start '/boom'.
            d is not back after 5 s (waited until launchd reports a new process). Look at launchd_service and launchd_logs for why.""");
    assertThat(fakes.paused).isEqualTo(2 + 4);
  }

  @Test
  void aRefusedKickstartIsAnError() {
    fakes.answer(PRINT + "system/d", 0, printed("running", "8", ""))
        .answer(SUDO_TRUE, 0, "")
        .answer("/usr/bin/sudo -n /bin/launchctl kickstart -k system/d", 37, "Operation not permitted\n");
    assertThatThrownBy(() -> fakes.service(true, "[d]\ndomain = system\nrestart = yes").restart("d", false))
        .isInstanceOf(IOException.class)
        .hasMessage("launchctl would not restart d (exit 37): Operation not permitted");
    assertThat(fakes.paused).isZero();
  }

  @Test
  void withoutSudoADaemonIsAskedToEndAndLaunchdStartsItAgain() throws Exception {
    fakes.answer(PRINT + "system/d", 0, printed("running", "8", ""))
        .answer(PRINT + "system/d", 0, printed("not running", "", "143"))
        .answer(PRINT + "system/d", 0, printed("running", "8", ""))
        .answer(PRINT + "system/d", 0, printed("running", "12", ""));
    fakes.alive.put(8L, 1);
    final LaunchdService service = fakes.service(true, "[d]\ndomain = system\nrestart = yes");
    assertThat(service.restart("d", false))
        .isEqualTo(
            """
            Did: SIGTERM to pid 8, and launchd starts it again if its plist says KeepAlive (there is no sudo without a password for a kickstart).
            d is back after 7 s: running, pid 12; launchd reports a new process.""");
    assertThat(fakes.terminated).containsExactly(8L);
    assertThat(fakes.ran).noneMatch(line -> line.contains("kickstart"));
    assertThat(fakes.probed).isEmpty();
  }

  @Test
  void aProcessThatCannotBeSignalledOrWillNotLeaveIsAnError() {
    fakes.answer(PRINT + "system/d", 0, printed("running", "8", ""));
    fakes.unsignalled.add(8L);
    final LaunchdService service = fakes.service(true, "[d]\ndomain = system\nrestart = yes");
    assertThatThrownBy(() -> service.restart("d", false))
        .isInstanceOf(IOException.class)
        .hasMessage("Could not signal pid 8 of d. Run it yourself: sudo /bin/launchctl kickstart -k system/d");
    fakes.unsignalled.clear();
    fakes.alive.put(8L, 1000);
    assertThatThrownBy(() -> service.restart("d", false))
        .isInstanceOf(IOException.class)
        .hasMessage("d: the old process (pid 8) is still there after 60 s. Nothing more was done.");
    assertThat(fakes.paused).isEqualTo(60);
  }

  @Test
  void aDaemonThatIsNotRunningIsOnlyWaitedFor() throws Exception {
    fakes.answer(PRINT + "system/d", 0, printed("not running", "", "1"))
        .answer(PRINT + "system/d", 0, printed("running", "5", "1"));
    assertThat(fakes.service(true, "[d]\ndomain = system\nrestart = yes").restart("d", false))
        .isEqualTo(
            """
            Did: nothing, it is not running: wait for launchd to start it (KeepAlive).
            d is back after 2 s: running, pid 5; launchd reports a new process.""");
    assertThat(fakes.terminated).isEmpty();
  }

  @Test
  void readsOnlyTheTopLevelOfWhatLaunchctlPrints() {
    assertThat(LaunchdService.fields(printed("running", "100", "143")))
        .containsExactlyEntriesOf(
            new java.util.LinkedHashMap<>() {
              {
                put("active count", "1");
                put("path", "/Library/LaunchDaemons/x.plist");
                put("type", "LaunchDaemon");
                put("state", "running");
                put("program", "/bin/bash");
                put("stdout path", "/tmp/out.log");
                put("runs", "2");
                put("pid", "100");
                put("last exit code", "143");
              }
            });
    assertThat(LaunchdService.fields("\tstate = a\n\tstate = b\n\t = c\n")).isEqualTo(Map.of("state", "a"));
    assertThat(new LaunchdService.Status(true, "t", Map.of("pid", "12345678901")).pid()).isZero();
  }

  @Test
  void timesAndSizesAreShort() {
    assertThat(LaunchdService.lasting(Duration.ofHours(51).plusMinutes(7))).isEqualTo("2d 3h");
    assertThat(LaunchdService.lasting(Duration.ofMinutes(185))).isEqualTo("3h 5m");
    assertThat(LaunchdService.lasting(Duration.ofSeconds(59))).isEqualTo("0m");
    assertThat(LaunchdService.lasting(Duration.ofMinutes(-5))).isEqualTo("0m");
    assertThat(LaunchdService.size(1023)).isEqualTo("1023 bytes");
    assertThat(LaunchdService.size(1024)).isEqualTo("1 KB");
    assertThat(LaunchdService.size((1 << 20) - 1)).isEqualTo("1023 KB");
    assertThat(LaunchdService.size(3 << 19)).isEqualTo("1.5 MB");
  }
}
