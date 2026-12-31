// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

/** A wait between two looks at a service. */
@FunctionalInterface
interface Pause {

  /** Waits so many seconds. */
  void seconds(int seconds) throws InterruptedException;
}
