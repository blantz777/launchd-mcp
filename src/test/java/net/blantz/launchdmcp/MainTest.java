// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {

  private final Fakes fakes = new Fakes().answer("/bin/launchctl print system/d", 0, Fakes.printed("running", "8", ""));

  private static String call(final List<SyncToolSpecification> tools, final String name, final Map<String, Object> arguments) {
    final SyncToolSpecification tool = tools.stream().filter(t -> t.tool().name().equals(name)).findFirst().orElseThrow();
    final McpSchema.CallToolResult result =
        tool.callHandler().apply(null, McpSchema.CallToolRequest.builder(name).arguments(arguments).build());
    return (Boolean.TRUE.equals(result.isError()) ? "ERROR " : "") + ((McpSchema.TextContent) result.content().get(0)).text();
  }

  @Test
  void theRestartToolIsListedOnlyWhenSwitchedOn() {
    final LaunchdService service = fakes.service(true, "[d]\ndomain = system\nrestart = yes");
    final List<SyncToolSpecification> readOnly = Main.tools(service, McpJsonDefaults.getMapper(), false);
    assertThat(readOnly).extracting(t -> t.tool().name()).containsExactly("launchd_services", "launchd_service", "launchd_logs");
    assertThat(readOnly).allSatisfy(t -> {
      assertThat(t.tool().annotations().readOnlyHint()).isTrue();
      assertThat(t.tool().annotations().destructiveHint()).isFalse();
      assertThat(t.tool().annotations().idempotentHint()).isTrue();
      assertThat(t.tool().description()).isNotBlank();
      assertThat(t.tool().inputSchema().get("type")).isEqualTo("object");
    });
    final List<SyncToolSpecification> all = Main.tools(service, McpJsonDefaults.getMapper(), true);
    assertThat(all).hasSize(4);
    final McpSchema.Tool restart = all.get(3).tool();
    assertThat(restart.name()).isEqualTo("launchd_restart");
    assertThat(restart.annotations().readOnlyHint()).isFalse();
    assertThat(restart.annotations().destructiveHint()).isTrue();
    assertThat(restart.annotations().idempotentHint()).isFalse();
    assertThat(restart.description()).contains("only when the user asked for this restart");
    // No tool takes anything but a label, a log's name, a count, a text to look for and a dry run.
    assertThat(all.stream().flatMap(t -> ((Map<?, ?>) t.tool().inputSchema().get("properties")).keySet().stream()).map(String::valueOf).distinct().toList())
        .containsExactlyInAnyOrder("label", "file", "lines", "contains", "dry_run");
  }

  @Test
  void everyToolReachesItsService(@TempDir final Path dir) throws Exception {
    final Path log = Files.writeString(dir.resolve("d.log"), "one\ntwo\n");
    final List<SyncToolSpecification> tools =
        Main.tools(fakes.service(true, "[d]\ndomain = system\nrestart = yes\nlog = " + log), McpJsonDefaults.getMapper(), true);
    assertThat(call(tools, "launchd_services", Map.of())).startsWith("d  running  pid 8  last exit none recorded");
    assertThat(call(tools, "launchd_services", null)).startsWith("d  running");
    assertThat(call(tools, "launchd_service", Map.of("label", "d"))).startsWith("d (system/d)\nstate: running");
    assertThat(call(tools, "launchd_service", Map.of())).startsWith("ERROR '' is not one of the services");
    assertThat(call(tools, "launchd_logs", Map.of("label", "d"))).isEqualTo(log + ": 2 lines\none\ntwo");
    assertThat(call(tools, "launchd_logs", Map.of("label", "d", "file", "d.log", "lines", 1, "contains", "T"))).isEqualTo(log + ": 1 line with 'T'\ntwo");
    assertThat(call(tools, "launchd_restart", Map.of("label", "d", "dry_run", true))).startsWith("Dry run: nothing was touched.");
    assertThat(call(tools, "launchd_restart", Map.of("label", "x"))).startsWith("ERROR 'x' is not one of the services");
    assertThat(fakes.terminated).isEmpty();
  }

  @Test
  void commandsPrintAndEnd(@TempDir final Path dir) {
    final Config good = Config.parse(Fakes.FILE, List.of("[d]", "domain = system"), dir, false);
    final LaunchdService service = fakes.service(false, "[d]\ndomain = system");
    assertThat(Main.command(new String[0], good, service, null)).isEqualTo(-1);
    assertThat(run(good, service, "check")).isEqualTo("0 Services file: /etc/services.conf\nd  running  pid 8  last exit none recorded  runs 2\nThe restart tool is off (LAUNCHD_ALLOW_RESTART is not true).\n");
    final Config none = Config.from(Map.of(), dir);
    assertThat(run(none, Main.service(none), "check")).startsWith("1 Services file: " + none.file() + "\nThere is no services file at ");
    assertThat(run(good, service, "version")).isEqualTo("0 launchd-mcp dev\n");
    assertThat(run(good, service, "--version")).isEqualTo("0 launchd-mcp dev\n");
    for (final String help : List.of("help", "--help", "-h")) {
      assertThat(run(good, service, help)).startsWith("0 launchd-mcp: an MCP server");
    }
    assertThat(run(good, service, "restart")).startsWith("2 Unknown command 'restart'.\n\nlaunchd-mcp: an MCP server");
    assertThat(Main.INSTRUCTIONS).contains("only when the user asked for that restart");
  }

  private static String run(final Config config, final LaunchdService service, final String... args) {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final int code = Main.command(args, config, service, new PrintStream(out, true, StandardCharsets.UTF_8));
    return code + " " + out.toString(StandardCharsets.UTF_8);
  }

  @Test
  void servesMcpOnAPairOfStreams() throws Exception {
    final java.io.PipedOutputStream toServer = new java.io.PipedOutputStream();
    final ByteArrayOutputStream fromServer = new ByteArrayOutputStream();
    final Config config = Config.parse(Fakes.FILE, List.of("[d]", "domain = system", "restart = yes"), Path.of("/Users/op"), true);
    final var server = Main.serve(config, fakes.service(true, "[d]\ndomain = system\nrestart = yes"), new java.io.PipedInputStream(toServer), fromServer);
    try {
      toServer.write(
          ("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                  + "\"clientInfo\":{\"name\":\"test\",\"version\":\"0\"}}}\n"
                  + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n"
                  + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}\n")
              .getBytes(StandardCharsets.UTF_8));
      toServer.flush();
      for (int i = 0; i < 100 && !fromServer.toString(StandardCharsets.UTF_8).contains("launchd_restart"); i++) {
        Thread.sleep(100);
      }
      assertThat(fromServer.toString(StandardCharsets.UTF_8))
          .contains("\"name\":\"launchd-mcp\"")
          .contains("Restart a service only when the user asked")
          .contains("\"launchd_services\"")
          .contains("\"launchd_restart\"");
    } finally {
      server.close();
    }
  }

  @Test
  void theVersionComesFromTheJar() {
    assertThat(Main.version(null)).isEqualTo("dev");
    assertThat(Main.version(" ")).isEqualTo("dev");
    assertThat(Main.version("1.2.3")).isEqualTo("1.2.3");
  }

  @Test
  void argumentsAreReadForgivingly() {
    final Map<String, Object> a = new HashMap<>();
    a.put("n", 7);
    a.put("s", " 12 ");
    a.put("bad", "many");
    a.put("yes", true);
    a.put("text", "TRUE");
    assertThat(Main.integer(a, "n", 50)).isEqualTo(7);
    assertThat(Main.integer(a, "s", 50)).isEqualTo(12);
    assertThat(Main.integer(a, "bad", 50)).isEqualTo(50);
    assertThat(Main.integer(a, "none", 50)).isEqualTo(50);
    assertThat(Main.bool(a, "yes")).isTrue();
    assertThat(Main.bool(a, "text")).isTrue();
    assertThat(Main.bool(a, "none")).isFalse();
    assertThat(Main.string(a, "none")).isEmpty();
    assertThat(Main.string(a, "n")).isEqualTo("7");
  }
}
