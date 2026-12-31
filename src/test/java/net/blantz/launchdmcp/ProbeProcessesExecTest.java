// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ProbeProcessesExecTest {

  @Test
  void theProbeReportsTheStatusAndFollowsNoRedirect() throws IOException {
    final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/ok", exchange -> { exchange.sendResponseHeaders(200, -1); exchange.close(); });
    server.createContext("/down", exchange -> { exchange.sendResponseHeaders(503, -1); exchange.close(); });
    server.createContext("/moved", exchange -> {
      exchange.getResponseHeaders().add("Location", "/ok");
      exchange.sendResponseHeaders(302, -1);
      exchange.close();
    });
    server.start();
    final String base = "http://127.0.0.1:" + server.getAddress().getPort();
    final Probe probe = Probe.http(Duration.ofSeconds(5));
    try {
      assertThat(probe.status(base + "/ok")).isEqualTo(200);
      assertThat(probe.status(base + "/down")).isEqualTo(503);
      assertThat(probe.status(base + "/moved")).isEqualTo(302);
      Thread.currentThread().interrupt();
      assertThatThrownBy(() -> probe.status(base + "/ok")).isInstanceOf(IOException.class).hasMessage("interrupted");
      assertThat(Thread.interrupted()).isTrue();
    } finally {
      server.stop(0);
    }
    assertThatThrownBy(() -> probe.status(base + "/ok")).isInstanceOf(IOException.class);
    assertThatThrownBy(() -> probe.status("no address")).isInstanceOf(IOException.class).hasMessage("not an address: no address");
  }

  @Test
  void processesAreSeenAndAskedToEnd() throws Exception {
    final long self = ProcessHandle.current().pid();
    assertThat(Processes.SYSTEM.alive(self)).isTrue();
    assertThat(Processes.SYSTEM.started(self)).get().matches(at -> at.isBefore(Instant.now().plusSeconds(1)));
    final Process sleeper = new ProcessBuilder("sleep", "60").start();
    assertThat(Processes.SYSTEM.alive(sleeper.pid())).isTrue();
    assertThat(Processes.SYSTEM.terminate(sleeper.pid())).isTrue();
    assertThat(sleeper.waitFor(10, TimeUnit.SECONDS)).isTrue();
    assertThat(sleeper.exitValue()).isEqualTo(143);
    assertThat(Processes.SYSTEM.alive(sleeper.pid())).isFalse();
    assertThat(Processes.SYSTEM.terminate(sleeper.pid())).isFalse();
    assertThat(Processes.SYSTEM.started(sleeper.pid())).isEmpty();
  }

  @Test
  void runsACommandAndKeepsItsOutputAndExitCode() throws IOException {
    final Runner.Result result = new Exec(Duration.ofSeconds(20)).run(List.of("sh", "-c", "echo out; echo err >&2; exit 3"));
    assertThat(result.exit()).isEqualTo(3);
    assertThat(result.ok()).isFalse();
    assertThat(result.output()).contains("out").contains("err");
    assertThat(new Exec(Duration.ofSeconds(20)).run(List.of("true")).ok()).isTrue();
  }

  @Test
  void keepsNoMoreOutputThanTheCap() throws IOException {
    final Runner.Result result = new Exec(Duration.ofSeconds(30)).run(List.of("sh", "-c", "head -c 1200000 /dev/zero"));
    assertThat(result.output()).hasSize(Exec.MAX_OUTPUT);
  }

  @Test
  void stopsACommandThatTakesTooLong() {
    assertThatThrownBy(() -> new Exec(Duration.ofMillis(300)).run(List.of("sleep", "30")))
        .isInstanceOf(IOException.class)
        .hasMessage("Timed out after 0 s: sleep");
  }

  @Test
  void saysSoWhenAProgramCannotStart() {
    assertThatThrownBy(() -> new Exec(Duration.ofSeconds(5)).run(List.of("/no/such/launchctl", "print")))
        .isInstanceOf(IOException.class)
        .hasMessage("Could not start '/no/such/launchctl'.");
  }

  @Test
  void anInterruptedWaitStopsTheCommand() {
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> new Exec(Duration.ofSeconds(30)).run(List.of("sleep", "30")))
          .isInstanceOf(IOException.class)
          .hasMessage("Interrupted: sleep");
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }
}
