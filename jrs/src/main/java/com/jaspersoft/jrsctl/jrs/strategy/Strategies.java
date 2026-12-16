package com.jaspersoft.jrsctl.jrs.strategy;

import com.jaspersoft.jrsctl.core.config.Config;
import com.jaspersoft.jrsctl.core.platform.Platform;
import com.jaspersoft.jrsctl.core.redact.Redactor;
import com.jaspersoft.jrsctl.jrs.api.Capability;
import com.jaspersoft.jrsctl.jrs.api.ExportImportStrategy;
import com.jaspersoft.jrsctl.jrs.api.ExportRequest;
import com.jaspersoft.jrsctl.jrs.api.ImportRequest;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import com.jaspersoft.jrsctl.jrs.rest.RestException;
import com.jaspersoft.jrsctl.jrs.vendor.BuildomaticLocator;
import com.jaspersoft.jrsctl.jrs.vendor.VendorTools;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Strategy selection (spec §9.2): REST when the {@code EXPORT_ASYNC}/{@code IMPORT_ASYNC} probe
 * passes and the request is not a full-server export on the server host; vendor CLI when the
 * request is full-server and the configuration names an installation (ADR-0051: from another
 * machine a full-server export is the REST export's {@code everything} parameter), when the probe
 * fails or the server cannot be reached, or when {@code --strategy} forces it. Invariants: every
 * selection carries a one-line reason for the plan summary; a forced kind wins except for an import
 * that brings a source keystore, which always uses the vendor tools because {@code js-import
 * --keystore} must run against a stopped server; an unreachable server or a probe that fails for
 * any reason other than refused credentials selects the vendor tools; refused credentials (HTTP 401
 * or 403) propagate as a {@link RestException}, because falling back would stop the production
 * service over a wrong password.
 */
public final class Strategies {

  /** The chosen strategy and why, in one line for the plan summary. */
  public record Selection(ExportImportStrategy strategy, String reason) {
    public Selection {
      Objects.requireNonNull(strategy, "strategy");
      Objects.requireNonNull(reason, "reason");
    }

    public ExportImportStrategy.Kind kind() {
      return strategy.kind();
    }
  }

  private final RestStrategy rest;
  private final VendorCliStrategy vendor;

  public Strategies(RestStrategy rest, VendorCliStrategy vendor) {
    this.rest = Objects.requireNonNull(rest, "rest");
    this.vendor = Objects.requireNonNull(vendor, "vendor");
  }

  /** Production wiring with the default vendor-tool timeout. */
  public static Strategies standard(Platform platform, Redactor redactor) {
    return standard(platform, redactor, VendorTools.DEFAULT_TIMEOUT);
  }

  /**
   * Production wiring: real polling, vendor tools built on the platform and bounded by {@code
   * vendorTimeout} ({@code vendor.timeoutMinutes}; zero means no limit).
   */
  public static Strategies standard(
      Platform platform, Redactor redactor, java.time.Duration vendorTimeout) {
    Objects.requireNonNull(platform, "platform");
    Objects.requireNonNull(redactor, "redactor");
    Objects.requireNonNull(vendorTimeout, "vendorTimeout");
    return new Strategies(
        new RestStrategy(),
        new VendorCliStrategy(
            new BuildomaticLocator(platform),
            new VendorTools(platform.processes(), platform.files(), redactor, vendorTimeout)));
  }

  public Selection select(
      Config config,
      JrsAdapter adapter,
      ExportRequest request,
      Optional<ExportImportStrategy.Kind> forced) {
    Objects.requireNonNull(config, "config");
    Objects.requireNonNull(request, "request");
    return select(
        adapter,
        Capability.EXPORT_ASYNC,
        request.fullServer(),
        // a tools-only buildomatic's js-export acts on another schema (ADR-0052): REST, as from
        // any machine without the installation
        config.server().namesInstallation(),
        forced);
  }

  public Selection select(
      Config config,
      JrsAdapter adapter,
      ImportRequest request,
      Optional<ExportImportStrategy.Kind> forced) {
    Objects.requireNonNull(config, "config");
    Objects.requireNonNull(request, "request");
    if (request.sourceKeystore().isPresent()) {
      String reason =
          "vendor CLI: importing a source keystore runs js-import --keystore with the service"
              + " stopped, so the running server picks the new keys up on restart";
      if (forced.isPresent() && forced.get() == ExportImportStrategy.Kind.REST) {
        reason += " (--strategy rest cannot apply to this request)";
      }
      return new Selection(vendor, reason);
    }
    return select(adapter, Capability.IMPORT_ASYNC, false, true, forced);
  }

  /**
   * ADR-0051 (issue #265): a full-server export is {@code js-export --everything} where the
   * installation is ({@code local}); from another machine there is no js-export, so it is the REST
   * export's {@code everything} parameter when the probe passes, and the vendor tools (which the
   * caller then refuses, naming why) when it fails.
   */
  private Selection select(
      JrsAdapter adapter,
      Capability needed,
      boolean fullServer,
      boolean local,
      Optional<ExportImportStrategy.Kind> forced) {
    Objects.requireNonNull(adapter, "adapter");
    Objects.requireNonNull(forced, "forced");
    if (forced.isPresent()) {
      return switch (forced.get()) {
        case REST -> new Selection(rest, "REST forced by --strategy rest");
        case VENDOR_CLI -> new Selection(vendor, "vendor CLI forced by --strategy vendor");
      };
    }
    if (fullServer && local) {
      return new Selection(vendor, "vendor CLI: a full-server export uses js-export");
    }
    Set<Capability> caps;
    try {
      caps = adapter.capabilities();
    } catch (RestException e) {
      if (e.authenticationFailure()) {
        throw e;
      }
      return new Selection(
          vendor, "vendor CLI: capability probe failed (" + Failures.describe(e) + ")");
    } catch (RuntimeException e) {
      return new Selection(
          vendor, "vendor CLI: capability probe failed (" + Failures.describe(e) + ")");
    }
    if (caps.contains(needed)) {
      if (fullServer) {
        return new Selection(
            rest,
            "REST: "
                + needed
                + " probe passed; no installation here for js-export, so the full-server export"
                + " is the REST export's everything parameter (repository, permissions, report"
                + " jobs, users, roles, server settings), service stays up");
      }
      return new Selection(rest, "REST: " + needed + " probe passed, service stays up");
    }
    return new Selection(vendor, "vendor CLI: " + needed + " probe failed on this server");
  }
}
