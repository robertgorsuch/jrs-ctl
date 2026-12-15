package com.jaspersoft.jrsctl.ops;

import com.jaspersoft.jrsctl.core.JrsctlHome;
import com.jaspersoft.jrsctl.core.compat.CompatMatrix;
import com.jaspersoft.jrsctl.core.config.Config;
import com.jaspersoft.jrsctl.core.platform.LinuxInit;
import com.jaspersoft.jrsctl.core.platform.Platform;
import com.jaspersoft.jrsctl.core.redact.Redactor;
import com.jaspersoft.jrsctl.core.secrets.SecretResolver;
import com.jaspersoft.jrsctl.core.state.StateStore;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import java.time.Clock;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Everything an operation needs, assembled once by the application bootstrap and handed to every
 * operation (spec §4). Invariants: {@code config} is already validated against the schema; {@code
 * stateStore} and {@code adapter} are lazy so read-only operations that never touch the server or
 * the journal never open them, and the adapter supplier throws {@link
 * com.jaspersoft.jrsctl.jrs.api.JrsUnreachableException} or {@link
 * com.jaspersoft.jrsctl.core.config.ConfigException} rather than returning a half-connected
 * adapter; {@code interactive} is false whenever the operator passed {@code --yes} or stdin is not
 * a console, and no operation then waits for a human; {@code hostInit} reports what supervises
 * services on this host and is the real {@code /proc} reading outside tests, so a test can name the
 * init system it assumes instead of depending on the machine it runs on.
 */
public record Services(
    JrsctlHome home,
    Config config,
    Platform platform,
    SecretResolver secrets,
    Redactor redactor,
    CompatMatrix matrix,
    Supplier<StateStore> stateStore,
    Supplier<JrsAdapter> adapter,
    Clock clock,
    boolean interactive,
    Supplier<LinuxInit.Detected> hostInit) {

  /** The usual assembly: the init system is read from this host. */
  public Services(
      JrsctlHome home,
      Config config,
      Platform platform,
      SecretResolver secrets,
      Redactor redactor,
      CompatMatrix matrix,
      Supplier<StateStore> stateStore,
      Supplier<JrsAdapter> adapter,
      Clock clock,
      boolean interactive) {
    this(
        home,
        config,
        platform,
        secrets,
        redactor,
        matrix,
        stateStore,
        adapter,
        clock,
        interactive,
        LinuxInit::detect);
  }

  public Services {
    Objects.requireNonNull(home, "home");
    Objects.requireNonNull(config, "config");
    Objects.requireNonNull(platform, "platform");
    Objects.requireNonNull(secrets, "secrets");
    Objects.requireNonNull(redactor, "redactor");
    Objects.requireNonNull(matrix, "matrix");
    Objects.requireNonNull(stateStore, "stateStore");
    Objects.requireNonNull(adapter, "adapter");
    Objects.requireNonNull(clock, "clock");
    Objects.requireNonNull(hostInit, "hostInit");
  }
}
