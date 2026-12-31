// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogsTest {

  @Test
  void returnsTheLastLinesOldestFirst(@TempDir final Path dir) throws IOException {
    final Path log = Files.writeString(dir.resolve("a.log"), "one\ntwo ERROR\nthree\nfour error\n");
    assertThat(Logs.tail(log, 2, "")).isEqualTo(log + ": 2 lines\nthree\nfour error");
    assertThat(Logs.tail(log, 50, "")).isEqualTo(log + ": 4 lines\none\ntwo ERROR\nthree\nfour error");
    assertThat(Logs.tail(log, 0, "")).isEqualTo(log + ": 1 line\nfour error");
    assertThat(Logs.tail(log, -3, "Error")).isEqualTo(log + ": 1 line with 'Error'\nfour error");
    assertThat(Logs.tail(log, 5, "Error")).isEqualTo(log + ": 2 lines with 'Error'\ntwo ERROR\nfour error");
    assertThat(Logs.tail(log, 5, "nothing")).isEqualTo(log + ": 0 lines with 'nothing'");
    assertThat(Logs.tail(Files.writeString(dir.resolve("empty.log"), ""), 5, "")).isEqualTo(dir.resolve("empty.log") + ": 0 lines");
  }

  @Test
  void neverReturnsMoreThanTheCap(@TempDir final Path dir) throws IOException {
    final Path log = Files.writeString(dir.resolve("a.log"), "x\n".repeat(Logs.MAX_LINES + 20));
    assertThat(Logs.tail(log, 100_000, "").lines()).hasSize(Logs.MAX_LINES + 1);
  }

  @Test
  void readsOnlyTheEndOfAHugeFile(@TempDir final Path dir) throws IOException {
    final String line = "0123456789abcdef".repeat(4) + "\n";
    final Path log = Files.writeString(dir.resolve("big.log"), "FIRST\n" + line.repeat(Logs.WINDOW / line.length() + 10) + "LAST\n");
    assertThat(Files.size(log)).isGreaterThan(Logs.WINDOW);
    assertThat(Logs.tail(log, 2, "")).isEqualTo(log + ": 2 lines, from the file's last 2 MB\n" + line + "LAST");
    assertThat(Logs.tail(log, 5, "first")).isEqualTo(log + ": 0 lines with 'first', from the file's last 2 MB");
    // The window opens in the middle of a line: that piece is not handed on as if it were one.
    final Path cut = Files.writeString(dir.resolve("cut.log"), "abc" + "\n" + "y".repeat(Logs.WINDOW - 3) + "\nend\n");
    assertThat(Logs.tail(cut, 5, "")).isEqualTo(cut + ": 1 line, from the file's last 2 MB\nend");
  }

  @Test
  void aFileThatIsNotThereIsSaidSo(@TempDir final Path dir) {
    assertThatThrownBy(() -> Logs.tail(dir.resolve("none.log"), 5, ""))
        .isInstanceOf(IOException.class)
        .hasMessageStartingWith(dir.resolve("none.log") + " is not there");
    assertThatThrownBy(() -> Logs.tail(dir, 5, "")).isInstanceOf(IOException.class);
  }

  @Test
  void linesComeWithoutControlCharactersAndNotEndless() {
    assertThat(Logs.clean("\u001B[31mred\u001B[0m\tand\u0007 bell\r")).isEqualTo("red\tand bell");
    assertThat(Logs.clean("a".repeat(Logs.MAX_LINE))).hasSize(Logs.MAX_LINE);
    assertThat(Logs.clean("a".repeat(Logs.MAX_LINE + 1))).isEqualTo("a".repeat(Logs.MAX_LINE) + " ...");
  }
}
