package com.jaspersoft.jrsctl.core.platform;

import static java.util.Objects.requireNonNull;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@link ServiceController} for a Windows service driven by {@code sc.exe}. Invariants: state comes
 * from the {@code STATE} line of {@code sc.exe query <name>} (a missing service or an unparsable
 * answer is {@code UNKNOWN}); {@code stop}/{@code start} issue the request once and then poll,
 * because {@code sc.exe} returns while the transition is still pending; a stop requested on a
 * service that is already stopped is a no-op.
 */
public final class WindowsServiceController extends PollingServiceController {

  /**
   * A line of {@code sc.exe query} of the form {@code <label> : <code> <NAME>}. The label is
   * localized on non-English Windows, so the state is read from the numeric code (GA review #51).
   */
  private static final Pattern STATE_LINE =
      Pattern.compile("^\\s*([^:\\s][^:]*?)\\s*:\\s*(\\d+)\\s+(\\S+)");

  private final String serviceName;

  public WindowsServiceController(ProcessRunner runner, String serviceName) {
    this(runner, serviceName, DEFAULT_POLL_INTERVAL);
  }

  WindowsServiceController(ProcessRunner runner, String serviceName, Duration pollInterval) {
    super(runner, pollInterval);
    this.serviceName = requireNonNull(serviceName, "serviceName");
  }

  @Override
  public State state() {
    Optional<Invocation> query =
        invoke(List.of(WindowsTools.path("sc.exe"), "query", serviceName), QUERY_TIMEOUT);
    if (query.isEmpty() || !query.get().result().ok()) {
      return State.UNKNOWN;
    }
    return parseState(query.get().text());
  }

  static State parseState(List<String> lines) {
    for (String line : lines) {
      Matcher m = STATE_LINE.matcher(line);
      if (!m.find()) {
        continue;
      }
      State byCode = fromCode(m.group(2));
      String name = m.group(3).toUpperCase(Locale.ROOT);
      // The TYPE line has the same shape ("TYPE : 10 WIN32_OWN_PROCESS"), so take a line only when
      // its label is STATE or its state name agrees with its code.
      boolean stateLabel = m.group(1).equalsIgnoreCase("STATE");
      if (byCode != State.UNKNOWN && (stateLabel || fromName(name) == byCode)) {
        return byCode;
      }
    }
    return State.UNKNOWN;
  }

  private static State fromCode(String code) {
    return switch (code) {
      case "4" -> State.RUNNING;
      case "1" -> State.STOPPED;
      case "2", "5" -> State.STARTING;
      case "3", "6" -> State.STOPPING;
      default -> State.UNKNOWN;
    };
  }

  private static State fromName(String name) {
    return switch (name) {
      case "RUNNING" -> State.RUNNING;
      case "STOPPED" -> State.STOPPED;
      case "START_PENDING", "CONTINUE_PENDING" -> State.STARTING;
      case "STOP_PENDING", "PAUSE_PENDING" -> State.STOPPING;
      default -> State.UNKNOWN;
    };
  }

  private static final String REMEDIATION =
      "run jrsctl from an elevated (administrator) prompt, or grant this account the right to"
          + " control the service";

  @Override
  public State stop(Duration timeout) {
    return stop(timeout, () -> false);
  }

  @Override
  public State stop(Duration timeout, BooleanSupplier cancelled) {
    long start = System.nanoTime();
    if (state() == State.STOPPED) {
      return State.STOPPED;
    }
    control(
        List.of(WindowsTools.path("sc.exe"), "stop", serviceName),
        QUERY_TIMEOUT,
        State.STOPPED,
        REMEDIATION);
    return await(State.STOPPED, remaining(start, timeout), cancelled);
  }

  @Override
  public State start(Duration timeout) {
    return start(timeout, () -> false);
  }

  @Override
  public State start(Duration timeout, BooleanSupplier cancelled) {
    long start = System.nanoTime();
    if (state() == State.RUNNING) {
      return State.RUNNING;
    }
    try {
      control(
          List.of(WindowsTools.path("sc.exe"), "start", serviceName),
          QUERY_TIMEOUT,
          State.RUNNING,
          REMEDIATION);
    } catch (ServiceControlException e) {
      // sc start during STOP_PENDING fails for timing, not rights; do not send the operator off to
      // elevate (GA review #392).
      if (state() == State.STOPPING) {
        throw new ServiceControlException(
            e.command(),
            e.exitCode(),
            e.getMessage().replace("; " + REMEDIATION, "")
                + "; the service is still stopping (STOP_PENDING): wait for it to settle or end"
                + " the lingering process, then re-run");
      }
      throw e;
    }
    return await(State.RUNNING, remaining(start, timeout), cancelled);
  }

  @Override
  public String describe() {
    return "Windows service " + serviceName;
  }
}
