package com.jaspersoft.jrsctl.ops.exim;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jaspersoft.jrsctl.core.json.Json;
import com.jaspersoft.jrsctl.jrs.api.Capability;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import com.jaspersoft.jrsctl.jrs.api.ServerIdentity;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * What {@code planImport} asked the server while it planned, so that {@code runs recover} can plan
 * the same import when the server is down (GA review #65). Invariants: only the three questions the
 * planner asks are recorded (the server identity, its capabilities and whether a URI exists); a
 * recording replays exactly the answers it holds and refuses any question it never saw, so a
 * recovered plan cannot silently differ from the one that was confirmed; the recording holds no
 * credentials, only version facts and repository URIs. It also holds the one choice planning makes
 * itself, the tag that makes the pre-import snapshot's name unique to the plan (GA review #63), so
 * a recovered plan names the same file; a recording without one names the snapshot as before.
 */
final class ServerInputs {

  private ServerIdentity identity;
  private Set<Capability> capabilities;
  private String capabilitiesError;
  private final Map<String, Boolean> exists = new LinkedHashMap<>();
  private String snapshotTag;

  Optional<String> snapshotTag() {
    return Optional.ofNullable(snapshotTag);
  }

  void snapshotTag(String tag) {
    this.snapshotTag = tag;
  }

  /** The adapter that answers from the real {@code target} and writes the answers down. */
  JrsAdapter recording(JrsAdapter target) {
    return (JrsAdapter)
        Proxy.newProxyInstance(
            JrsAdapter.class.getClassLoader(),
            new Class<?>[] {JrsAdapter.class},
            (proxy, method, args) -> {
              try {
                Object result = method.invoke(target, args);
                switch (method.getName()) {
                  case "identity" -> identity = (ServerIdentity) result;
                  case "capabilities" -> {
                    @SuppressWarnings("unchecked")
                    Set<Capability> caps = (Set<Capability>) result;
                    capabilities =
                        caps.isEmpty() ? EnumSet.noneOf(Capability.class) : EnumSet.copyOf(caps);
                  }
                  case "resourceExists" -> exists.put((String) args[0], (Boolean) result);
                  default -> {}
                }
                return result;
              } catch (InvocationTargetException e) {
                if ("capabilities".equals(method.getName())) {
                  capabilitiesError = String.valueOf(e.getCause().getMessage());
                }
                throw e.getCause();
              }
            });
  }

  /** The adapter that answers only from this recording; the server is never contacted. */
  @SuppressWarnings("ReferenceEquality") // equals() on the proxy is identity, by design
  JrsAdapter replaying() {
    return (JrsAdapter)
        Proxy.newProxyInstance(
            JrsAdapter.class.getClassLoader(),
            new Class<?>[] {JrsAdapter.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "identity" -> {
                    if (identity == null) {
                      throw notRecorded("the server identity");
                    }
                    yield identity;
                  }
                  case "capabilities" -> {
                    if (capabilitiesError != null) {
                      throw new IllegalStateException(capabilitiesError);
                    }
                    if (capabilities == null) {
                      throw notRecorded("the server capabilities");
                    }
                    yield capabilities;
                  }
                  case "resourceExists" -> {
                    Boolean known = exists.get((String) args[0]);
                    if (known == null) {
                      throw notRecorded("whether " + args[0] + " exists");
                    }
                    yield known;
                  }
                  case "close" -> null;
                  case "toString" -> "recorded server inputs";
                  case "hashCode" -> System.identityHashCode(proxy);
                  case "equals" -> proxy == args[0];
                  default -> throw notRecorded("the server's answer to " + method.getName());
                });
  }

  private static IllegalStateException notRecorded(String what) {
    return new IllegalStateException(
        "the plan needs "
            + what
            + ", which was not recorded when the run was planned, and the server is not asked"
            + " during recovery");
  }

  boolean isEmpty() {
    return identity == null && capabilities == null && exists.isEmpty();
  }

  String toJson() {
    ObjectNode node = Json.mapper().createObjectNode();
    if (identity != null) {
      ObjectNode id = node.putObject("identity");
      id.put("baseUrl", identity.baseUrl().toString());
      id.put("version", identity.version());
      id.put("edition", identity.edition().name());
      id.put("tenancy", identity.tenancy().name());
      ArrayNode features = id.putArray("features");
      new TreeSet<>(identity.features()).forEach(features::add);
      id.put("build", identity.build());
      id.put("dateFormat", identity.dateFormat());
    }
    if (capabilities != null) {
      ArrayNode caps = node.putArray("capabilities");
      capabilities.forEach(c -> caps.add(c.name()));
    }
    if (capabilitiesError != null) {
      node.put("capabilitiesError", capabilitiesError);
    }
    ObjectNode ex = node.putObject("exists");
    exists.forEach(ex::put);
    if (snapshotTag != null) {
      node.put("snapshotTag", snapshotTag);
    }
    return Json.write(node);
  }

  static ServerInputs parse(String json) {
    JsonNode node;
    try {
      node = Json.mapper().readTree(json);
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("the recorded server inputs are not JSON", e);
    }
    ServerInputs in = new ServerInputs();
    JsonNode id = node.path("identity");
    if (id.isObject()) {
      Set<String> features = new TreeSet<>();
      id.path("features").forEach(f -> features.add(f.asText()));
      in.identity =
          new ServerIdentity(
              URI.create(id.path("baseUrl").asText()),
              id.path("version").asText(),
              ServerIdentity.Edition.valueOf(id.path("edition").asText()),
              ServerIdentity.Tenancy.valueOf(id.path("tenancy").asText()),
              features,
              id.path("build").asText(),
              id.path("dateFormat").asText());
    }
    if (node.path("capabilities").isArray()) {
      in.capabilities = EnumSet.noneOf(Capability.class);
      node.path("capabilities").forEach(c -> in.capabilities.add(Capability.valueOf(c.asText())));
    }
    Optional.ofNullable(node.get("capabilitiesError"))
        .ifPresent(e -> in.capabilitiesError = e.asText());
    for (Map.Entry<String, JsonNode> e : node.path("exists").properties()) {
      in.exists.put(e.getKey(), e.getValue().asBoolean());
    }
    Optional.ofNullable(node.get("snapshotTag")).ifPresent(t -> in.snapshotTag = t.asText());
    return in;
  }
}
