// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import java.time.Instant;
import java.util.Optional;

/** What is asked of the running processes: only of pids launchd itself reported. */
interface Processes {

  /** When the process started, if the system says. */
  Optional<Instant> started(long pid);

  /** Whether the process is still there. */
  boolean alive(long pid);

  /** Asks the process to end (SIGTERM). False when there is none or it may not be signalled. */
  boolean terminate(long pid);

  /** The real ones, through the JDK. */
  Processes SYSTEM =
      new Processes() {
        @Override
        public Optional<Instant> started(final long pid) {
          return ProcessHandle.of(pid).flatMap(handle -> handle.info().startInstant());
        }

        @Override
        public boolean alive(final long pid) {
          return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
        }

        @Override
        public boolean terminate(final long pid) {
          return ProcessHandle.of(pid).map(ProcessHandle::destroy).orElse(false);
        }
      };
}
