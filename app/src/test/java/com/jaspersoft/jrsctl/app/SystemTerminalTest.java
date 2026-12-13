package com.jaspersoft.jrsctl.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import org.jline.terminal.TerminalBuilder;
import org.junit.jupiter.api.Test;

/**
 * GA review #399. No console exists under test, so Ctrl-C after a prompt cannot be driven here; it
 * stays a manual check (ADR-0037). What can be pinned is the builder choice that caused it: JLine
 * must not install native signal handlers, or SIGINT bypasses the shutdown hook.
 */
class SystemTerminalTest {

  @Test
  void should_not_let_jline_install_native_signal_handlers_when_building_the_terminal()
      throws Exception {
    TerminalBuilder builder = SystemTerminal.builder();

    Field field = TerminalBuilder.class.getDeclaredField("nativeSignals");
    field.setAccessible(true);
    assertThat(field.getBoolean(builder)).isFalse();
  }
}
