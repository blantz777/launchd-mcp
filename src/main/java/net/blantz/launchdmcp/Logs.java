// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reads the end of a log file. */
final class Logs {

  /** How much of a file's end is read, in bytes: a log can be gigabytes. */
  static final int WINDOW = 2 << 20;

  /** The most lines one call returns. */
  static final int MAX_LINES = 500;

  /** The most characters kept of one line. */
  static final int MAX_LINE = 2000;

  private Logs() {}

  /**
   * The last lines of a file.
   *
   * @param lines how many, at most {@link #MAX_LINES}
   * @param contains only lines that hold this text, whatever its case; empty for every line
   * @return a line that says what was read, then the lines, oldest first
   */
  static String tail(final Path file, final int lines, final String contains) throws IOException {
    if (!Files.isRegularFile(file)) {
      throw new IOException(file + " is not there (the service has not written it yet, or the services file names it wrongly).");
    }
    final int wanted = Math.max(1, Math.min(lines, MAX_LINES));
    final String text;
    final boolean whole;
    try (SeekableByteChannel channel = Files.newByteChannel(file)) {
      final long size = channel.size();
      whole = size <= WINDOW;
      channel.position(whole ? 0 : size - WINDOW);
      final ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(size, WINDOW));
      while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
        // Until the window is full or the file ends.
      }
      text = new String(buffer.array(), 0, buffer.position(), StandardCharsets.UTF_8);
    }
    final List<String> all = new ArrayList<>(text.lines().toList());
    if (!whole) {
      // The window starts in the middle of a line.
      all.remove(0);
    }
    final String needle = contains.toLowerCase(Locale.ROOT);
    final List<String> kept =
        all.stream().filter(line -> line.toLowerCase(Locale.ROOT).contains(needle)).map(Logs::clean).toList();
    final List<String> last = kept.subList(Math.max(0, kept.size() - wanted), kept.size());
    final StringBuilder out = new StringBuilder(file.toString());
    out.append(": ").append(last.size()).append(last.size() == 1 ? " line" : " lines");
    if (!needle.isEmpty()) {
      out.append(" with '").append(contains).append('\'');
    }
    out.append(whole ? "" : ", from the file's last " + (WINDOW >> 20) + " MB").append('\n');
    last.forEach(line -> out.append(line).append('\n'));
    return out.toString().stripTrailing();
  }

  /** A line made safe to hand on: no control characters (a log may hold terminal colours), not endless. */
  static String clean(final String line) {
    final String plain = line.replaceAll("\u001B\\[[0-9;]*[A-Za-z]", "").replaceAll("[\\p{Cntrl}&&[^\t]]", "");
    return plain.length() > MAX_LINE ? plain.substring(0, MAX_LINE) + " ..." : plain;
  }
}
