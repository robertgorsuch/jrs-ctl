package com.jaspersoft.jrsctl.ops.upgrade;

import com.jaspersoft.jrsctl.core.engine.CheckResult;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.engine.Step;
import com.jaspersoft.jrsctl.core.engine.StepResult;
import com.jaspersoft.jrsctl.core.event.EventSink;
import com.jaspersoft.jrsctl.core.platform.Durability;
import com.jaspersoft.jrsctl.core.state.Customization;
import com.jaspersoft.jrsctl.core.state.StateStore;
import com.jaspersoft.jrsctl.ops.customizations.DefaultCustomizationOperations;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Moves the customization registry between Tomcats (GA review #87). After an upgrade with {@code
 * --tomcat-dir} the server runs in the new Tomcat, and a registry that still named the files of the
 * old one would make the next upgrade reconcile the abandoned copies; {@code upgrade rollback}
 * moves them back. Invariants: a row keeps its original hash, its registration time and the
 * snapshot it was registered with (its stored reference, so the content is never copied); the step
 * writes the moves it is about to make to the run directory, synced, before it changes the store,
 * and a later execution or the compensation works from that list, so the step is idempotent and its
 * compensation reverses exactly the rows it moved and nothing registered by hand since.
 */
final class CustomizationRegistrySteps {

  static final String MOVE_TO_TARGET = "move-customization-registry";
  static final String MOVE_BACK = "move-customization-registry-back";
  private static final String AUDIT_MOVED = "customizations.moved";
  private static final String SEPARATOR = "\t";

  private CustomizationRegistrySteps() {}

  /** Moves every row under {@code from} to the same relative path under {@code to}. */
  static final class Move implements Step {
    private final UpgradeRuntime rt;
    private final Path from;
    private final Path to;
    private final String id;
    private final String phase;

    Move(UpgradeRuntime rt, Path from, Path to, String id, String phase) {
      this.rt = Objects.requireNonNull(rt, "rt");
      this.from = from.toAbsolutePath().normalize();
      this.to = to.toAbsolutePath().normalize();
      this.id = Objects.requireNonNull(id, "id");
      this.phase = Objects.requireNonNull(phase, "phase");
    }

    @Override
    public String id() {
      return id;
    }

    @Override
    public String title() {
      return "move the customization registry from " + from + " to " + to;
    }

    @Override
    public String phase() {
      return phase;
    }

    @Override
    public String detail() {
      return "registered paths under "
          + from
          + " are re-keyed under "
          + to
          + "; hashes and snapshots are kept";
    }

    @Override
    public CheckResult precheck(Context ctx) {
      return CheckResult.pass();
    }

    private Path movesFile(Context ctx) {
      return ctx.home().runDir(ctx.runId()).resolve(id + ".moves");
    }

    @Override
    public StepResult execute(Context ctx, EventSink out) {
      StateStore store = rt.store();
      try {
        Map<Path, Path> moves = readMoves(ctx);
        if (moves.isEmpty() && !Files.isRegularFile(movesFile(ctx))) {
          for (Customization c : store.customizations()) {
            Path p = c.path().toAbsolutePath().normalize();
            if (p.startsWith(from)) {
              moves.put(p, to.resolve(from.relativize(p)).normalize());
            }
          }
          writeMoves(ctx, moves);
        }
        int moved = 0;
        for (Map.Entry<Path, Path> m : moves.entrySet()) {
          ctx.cancel().checkpoint();
          if (move(store, m.getKey(), m.getValue())) {
            moved++;
          }
        }
        Logs.info(
            rt,
            ctx,
            out,
            this,
            moves.isEmpty()
                ? "no registered customization under " + from
                : moved + " of " + moves.size() + " registered customization(s) now under " + to);
        return StepResult.ok();
      } catch (IOException | RuntimeException e) {
        return Failures.recoverable(
            "cannot move the customization registry: " + Failures.describe(e),
            "run jrsctl customizations list; re-register under "
                + to
                + " by hand what is still listed under "
                + from);
      }
    }

    @Override
    public StepResult compensate(Context ctx, EventSink out) {
      StateStore store = rt.store();
      try {
        Map<Path, Path> moves = readMoves(ctx);
        for (Map.Entry<Path, Path> m : moves.entrySet()) {
          move(store, m.getValue(), m.getKey());
        }
        if (!moves.isEmpty()) {
          Logs.info(
              rt, ctx, out, this, moves.size() + " customization(s) registered under " + from);
        }
        return StepResult.ok();
      } catch (IOException | RuntimeException e) {
        return Failures.recoverable(
            "cannot move the customization registry back: " + Failures.describe(e),
            "run jrsctl customizations list; re-register under "
                + from
                + " by hand what is still listed under "
                + to);
      }
    }

    /**
     * Re-keys the row at {@code was} to {@code now}; false when there is no row at {@code was}
     * (already moved by an earlier attempt, or unregistered since).
     */
    private boolean move(StateStore store, Path was, Path now) {
      Optional<Customization> row =
          store.customizations().stream()
              .filter(c -> c.path().toAbsolutePath().normalize().equals(was))
              .findFirst();
      if (row.isEmpty()) {
        return false;
      }
      Customization c = row.get();
      String ref =
          c.snapshotRef()
              .orElse(
                  DefaultCustomizationOperations.runIdFor(was)
                      + "/"
                      + DefaultCustomizationOperations.STEP);
      store.registerCustomization(
          new Customization(now, c.originalSha256(), Optional.of(ref), c.registeredAt()));
      store.unregisterCustomization(was);
      store.audit(rt.actor(), AUDIT_MOVED, was + " -> " + now);
      return true;
    }

    private Map<Path, Path> readMoves(Context ctx) throws IOException {
      Map<Path, Path> moves = new LinkedHashMap<>();
      Path file = movesFile(ctx);
      if (!Files.isRegularFile(file)) {
        return moves;
      }
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        int tab = line.indexOf(SEPARATOR);
        if (tab > 0) {
          moves.put(Path.of(line.substring(0, tab)), Path.of(line.substring(tab + 1)));
        }
      }
      return moves;
    }

    private void writeMoves(Context ctx, Map<Path, Path> moves) throws IOException {
      Path file = movesFile(ctx);
      Files.createDirectories(file.getParent());
      List<String> lines = new ArrayList<>();
      moves.forEach((a, b) -> lines.add(a + SEPARATOR + b));
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Files.write(tmp, lines, StandardCharsets.UTF_8);
      Durability.sync(tmp);
      Durability.move(
          tmp,
          file,
          java.nio.file.StandardCopyOption.REPLACE_EXISTING,
          java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }
  }
}
