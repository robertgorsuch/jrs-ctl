package com.jaspersoft.jrsctl.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.json.Json;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Compares the plan a pending run was confirmed with (the JSON stored by {@link PlanJson}) against
 * the plan rebuilt for {@code runs recover}. Invariant: a recovered run replays the plan the
 * operator confirmed, so any difference in the ordered step list (id, phase, irreversibility) or in
 * a request-derived fingerprint input is reported and recovery refuses; inputs that describe live
 * state a run changes itself (server version, configuration hash, file and manifest hashes) are
 * skipped, since they differ after a partial run by design (GA review #40).
 */
public final class PlanDrift {

  private PlanDrift() {}

  /** Fingerprint keys (or key prefixes ending in ':') that legitimately change while a run goes. */
  private static final List<String> LIVE_STATE =
      List.of(
          "server",
          "serverVersion",
          "config",
          "masterProperties",
          // the upgrade package holds buildomatic, where the vendor script writes logs and
          // generated files while the run goes, so its size listing changes by design
          "package",
          "storageConfigSha256",
          "webappArchive",
          "file:",
          "target:",
          "hotfix:");

  /**
   * Empty when the rebuilt plan matches the stored one; otherwise a one-line description of the
   * first difference. A stored plan that cannot be read is itself a difference.
   */
  public static Optional<String> difference(String storedPlanJson, Plan rebuilt) {
    JsonNode stored;
    try {
      stored = Json.mapper().readTree(storedPlanJson);
    } catch (IOException | RuntimeException e) {
      return Optional.of("the stored plan is unreadable");
    }
    List<String> was = new ArrayList<>();
    stored
        .path("steps")
        .forEach(
            s ->
                was.add(
                    s.path("id").asText()
                        + "|"
                        + s.path("phase").asText()
                        + "|"
                        + s.path("irreversible").asBoolean(false)));
    if (was.isEmpty()) {
      return Optional.of("the stored plan lists no steps");
    }
    List<String> now = new ArrayList<>();
    for (Step s : rebuilt.steps()) {
      now.add(s.id() + "|" + s.phase() + "|" + s.irreversible());
    }
    if (!was.equals(now)) {
      return Optional.of(
          "its steps differ from the stored plan ("
              + was.size()
              + " stored, "
              + now.size()
              + " now"
              + firstStepDifference(was, now)
              + ")");
    }
    JsonNode inputs = stored.path("fingerprint").path("inputs");
    TreeSet<String> keys = new TreeSet<>();
    inputs.fieldNames().forEachRemaining(keys::add);
    keys.addAll(rebuilt.fingerprint().inputs().keySet());
    List<String> changed = new ArrayList<>();
    for (String key : keys) {
      if (liveState(key)) {
        continue;
      }
      String before = inputs.path(key).isMissingNode() ? null : inputs.path(key).asText();
      if (!java.util.Objects.equals(before, rebuilt.fingerprint().inputs().get(key))) {
        changed.add(key);
      }
    }
    return changed.isEmpty()
        ? Optional.empty()
        : Optional.of(
            "its inputs differ from the stored plan (" + String.join(", ", changed) + ")");
  }

  static boolean liveState(String key) {
    for (String live : LIVE_STATE) {
      if (live.endsWith(":") ? key.startsWith(live) : key.equals(live)) {
        return true;
      }
    }
    return false;
  }

  private static String firstStepDifference(List<String> was, List<String> now) {
    for (int i = 0; i < Math.max(was.size(), now.size()); i++) {
      String a = i < was.size() ? was.get(i) : "(none)";
      String b = i < now.size() ? now.get(i) : "(none)";
      if (!a.equals(b)) {
        return "; first at " + (i + 1) + ": " + id(a) + " vs " + id(b);
      }
    }
    return "";
  }

  private static String id(String entry) {
    int bar = entry.indexOf('|');
    return bar < 0 ? entry : entry.substring(0, bar);
  }
}
