package com.jaspersoft.jrsctl.app;

import java.io.IOException;
import java.util.Optional;
import org.jline.terminal.TerminalBuilder;

/**
 * The one JLine terminal of this process, shared by the guided menu's line editing ({@link
 * Prompter}) and the pager ({@link Pager}). Invariants: built at most once, from the JNI provider
 * only (no JNA, FFM, Jansi or exec provider, and never a dumb terminal; ADR-0037); never rebuilt
 * once building it has failed; empty when there is no console at all, since a piped or redirected
 * session gets nothing from either feature; closed by a shutdown hook.
 */
final class SystemTerminal {

  private static volatile boolean unavailable = false;
  private static volatile Optional<org.jline.terminal.Terminal> terminal = Optional.empty();

  private SystemTerminal() {}

  /**
   * The builder with every choice ADR-0037 makes. {@code nativeSignals(false)} matters (GA review
   * #399): by default JLine installs native handlers for INT and the other signals with the default
   * action, so a Ctrl-C after the "Run this plan?" prompt killed the JVM without running the
   * shutdown hook that cancels the run and compensates it (exit 130 on Linux, a bare exit on
   * Windows, the run left pending). Left alone, the JVM's own handler runs the hooks. A Ctrl-C
   * typed at a prompt is still read as a key by the line reader, which reports it as a {@code
   * UserInterruptException}.
   */
  static TerminalBuilder builder() {
    return TerminalBuilder.builder()
        .system(true)
        .provider("jni")
        .jni(true)
        .ffm(false)
        .jna(false)
        .jansi(false)
        .exec(false)
        .dumb(false)
        .nativeSignals(false);
  }

  static synchronized Optional<org.jline.terminal.Terminal> get() {
    if (unavailable || !Terminal.present()) {
      return Optional.empty();
    }
    if (terminal.isPresent()) {
      return terminal;
    }
    try {
      org.jline.terminal.Terminal built = builder().build();
      Runtime.getRuntime()
          .addShutdownHook(
              new Thread(
                  () -> {
                    try {
                      built.close();
                    } catch (IOException ignored) {
                      // best effort: the process is exiting either way
                    }
                  },
                  "jrsctl-jline-close"));
      terminal = Optional.of(built);
    } catch (Throwable e) {
      unavailable = true;
      terminal = Optional.empty();
    }
    return terminal;
  }
}
