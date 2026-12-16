package com.jaspersoft.jrsctl.ops.hotfix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.engine.RunOutcome;
import com.jaspersoft.jrsctl.core.state.HotfixFile;
import com.jaspersoft.jrsctl.core.state.HotfixState;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixOperations.ApplyOptions;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixOperations.RollbackOptions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HotfixRollbackTest {

  private static final ApplyOptions SIGNED = new ApplyOptions(false);
  private static final RollbackOptions PLAIN = new RollbackOptions(false);
  private static final RollbackOptions CASCADE = new RollbackOptions(true);

  @TempDir Path tmp;

  @Test
  void should_restore_original_hashes_and_delete_added_file_when_rolled_back() throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      String oldFoo = f.sha(HotfixFixture.FOO);
      String olderFoo = f.sha(HotfixFixture.FOO_OLDER);
      String bar = f.sha(HotfixFixture.BAR);
      assertThat(f.run(f.ops().planApply(f.buildWebInf(), SIGNED), "r-apply"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      f.fake.platform.controller.events.clear();

      Plan plan = f.ops().planRollback(HotfixFixture.ID, PLAIN);
      assertThat(HotfixFixture.ids(plan))
          .containsExactly(
              "stop-service",
              "restore-snapshot",
              "start-service",
              "wait-for-server",
              "record-rolled-back");
      assertThat(plan.byPhase().keySet()).containsExactly("rollback");
      assertThat(plan.summary().operation()).isEqualTo("hotfix.rollback");
      assertThat(plan.summary().backupLocations())
          .containsExactly(f.fake.home.snapshots().resolve("r-apply").resolve("snapshot"));

      assertThat(f.run(plan, "r-rollback")).isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.sha(HotfixFixture.FOO)).isEqualTo(oldFoo);
      assertThat(f.sha(HotfixFixture.FOO_OLDER)).isEqualTo(olderFoo);
      assertThat(f.sha(HotfixFixture.BAR)).isEqualTo(bar);
      assertThat(f.target(HotfixFixture.FIX)).doesNotExist();
      assertThat(f.fake.platform.controller.events).containsExactly("stop", "start");
      assertThat(f.ops().list())
          .singleElement()
          .extracting(h -> h.state())
          .isEqualTo(HotfixState.ROLLED_BACK);
      assertThat(f.store().installedHotfixes()).isEmpty();
    }
  }

  @Test
  void should_record_the_hashes_at_swap_time_when_the_tree_changed_after_the_plan_was_built()
      throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      // What upgrade --reapply-hotfixes does: the apply plan is built against the installed webapp,
      // then the whole webapp is replaced, and only then are the embedded steps run.
      Plan apply = f.ops().planApply(f.buildWebInf(), SIGNED);
      HotfixFixture.write(f.target(HotfixFixture.FOO), "foo bytes from the upgraded webapp");
      HotfixFixture.write(f.target(HotfixFixture.FIX), "fix shipped by the upgraded webapp");
      String fooAfterUpgrade = f.sha(HotfixFixture.FOO);
      String fixAfterUpgrade = f.sha(HotfixFixture.FIX);

      assertThat(f.run(apply, "r-reapply")).isInstanceOf(RunOutcome.Succeeded.class);

      Map<String, Optional<String>> before = new LinkedHashMap<>();
      for (HotfixFile row : f.store().hotfixFiles(HotfixFixture.ID)) {
        before.put(row.path().getFileName().toString(), row.beforeSha256());
      }
      assertThat(before.get("foo-1.2.3.jar"))
          .as("the before-hash must be what the swap actually replaced")
          .contains(fooAfterUpgrade);
      assertThat(before.get("fix.properties"))
          .as("the plan saw no fix.properties, but the upgraded webapp shipped one")
          .contains(fixAfterUpgrade);
    }
  }

  @Test
  void should_roll_back_cleanly_when_the_tree_changed_after_the_plan_was_built()
      throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      Plan apply = f.ops().planApply(f.buildWebInf(), SIGNED);
      HotfixFixture.write(f.target(HotfixFixture.FOO), "foo bytes from the upgraded webapp");
      HotfixFixture.write(f.target(HotfixFixture.FIX), "fix shipped by the upgraded webapp");
      String fooAfterUpgrade = f.sha(HotfixFixture.FOO);
      String fixAfterUpgrade = f.sha(HotfixFixture.FIX);
      assertThat(f.run(apply, "r-reapply2")).isInstanceOf(RunOutcome.Succeeded.class);

      RunOutcome outcome = f.run(f.ops().planRollback(HotfixFixture.ID, PLAIN), "r-rollback2");

      assertThat(outcome).as(f.events.toString()).isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.sha(HotfixFixture.FOO)).isEqualTo(fooAfterUpgrade);
      assertThat(f.sha(HotfixFixture.FIX))
          .as("a file the upgraded webapp shipped must come back, not be deleted")
          .isEqualTo(fixAfterUpgrade);
    }
  }

  /** GA review #85: restoring the snapshot would silently undo a change made since. */
  @Test
  void should_refuse_rollback_with_exit_2_when_an_owned_file_changed_since_apply()
      throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      assertThat(f.run(f.ops().planApply(f.buildWebInf(), SIGNED), "r-apply"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      HotfixFixture.write(f.target(HotfixFixture.FOO), "foo patched by hand after the hotfix");
      String handPatched = f.sha(HotfixFixture.FOO);

      assertThatThrownBy(() -> f.ops().planRollback(HotfixFixture.ID, PLAIN))
          .isInstanceOf(HotfixException.class)
          .hasMessageContaining("foo-1.2.3.jar has changed since " + HotfixFixture.ID)
          .satisfies(e -> assertThat(((HotfixException) e).exitCode()).isEqualTo(2));
      assertThat(f.sha(HotfixFixture.FOO)).isEqualTo(handPatched);
      assertThat(f.store().installedHotfixes()).hasSize(1);

      Files.delete(f.target(HotfixFixture.FIX));
      HotfixFixture.write(f.target(HotfixFixture.FOO), HotfixFixture.NEW_FOO);
      assertThatThrownBy(() -> f.ops().planRollback(HotfixFixture.ID, PLAIN))
          .hasMessageContaining("fix.properties is missing since " + HotfixFixture.ID);
    }
  }

  @Test
  void should_allow_reapply_after_rollback() throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      assertThat(f.run(f.ops().planApply(f.buildWebInf(), SIGNED), "r-apply1"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.run(f.ops().planRollback(HotfixFixture.ID, PLAIN), "r-rollback1"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.run(f.ops().planApply(f.buildWebInf(), SIGNED), "r-apply2"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.ops().list())
          .singleElement()
          .extracting(h -> h.installedRunId())
          .isEqualTo("r-apply2");
      assertThat(Files.readString(f.target(HotfixFixture.FOO))).isEqualTo(HotfixFixture.NEW_FOO);
    }
  }

  @Test
  void should_refuse_rollback_when_the_installed_runs_bundle_copy_is_gone() throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      assertThat(f.run(f.ops().planApply(f.buildWebInf(), SIGNED), "r-apply"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      Path manifest = f.fake.home.runDir("r-apply").resolve("bundle").resolve("manifest.json");
      assertThat(manifest).exists();
      Files.delete(manifest);

      assertThatThrownBy(() -> f.ops().planRollback(HotfixFixture.ID, PLAIN))
          .isInstanceOf(HotfixException.class)
          .hasMessageContaining("no readable bundle copy")
          .satisfies(e -> assertThat(((HotfixException) e).exitCode()).isEqualTo(2));
      assertThat(f.ops().list())
          .singleElement()
          .extracting(h -> h.state())
          .isEqualTo(HotfixState.INSTALLED);
    }
  }

  /**
   * A later hotfix that requires this one blocks its rollback like one sharing its files: rolling
   * the requirement out from under it leaves the store inconsistent (assessment item H6).
   */
  @Test
  void should_block_rollback_when_a_later_hotfix_requires_it() throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      assertThat(f.run(f.ops().planApply(f.buildWebInf(), SIGNED), "r-first"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      String dependent =
          HotfixFixture.NONE_MANIFEST
              .replace(
                  "\"id\": \"" + HotfixFixture.ID + "\"", "\"id\": \"" + HotfixFixture.ID2 + "\"")
              .replace(
                  "\"applies\"", "\"requires\": [\"" + HotfixFixture.ID + "\"],\n  \"applies\"");
      Path bundle =
          f.build(
              f.bundleDir(
                  "dependent",
                  dependent,
                  Map.of("payload/" + HotfixFixture.SCRIPT, HotfixFixture.SCRIPT_BYTES)));
      assertThat(f.run(f.ops().planApply(bundle, SIGNED), "r-second"))
          .isInstanceOf(RunOutcome.Succeeded.class);

      assertThatThrownBy(() -> f.ops().planRollback(HotfixFixture.ID, PLAIN))
          .isInstanceOf(HotfixException.class)
          .hasMessageContaining(HotfixFixture.ID2)
          .hasMessageContaining("requiring");
      Plan cascade = f.ops().planRollback(HotfixFixture.ID, CASCADE);
      assertThat(cascade.summary().target()).isEqualTo(HotfixFixture.ID2 + ", " + HotfixFixture.ID);
    }
  }

  @Test
  void should_stop_the_service_when_the_manifest_requires_a_restart_for_a_file_outside_web_inf()
      throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      String manifest =
          HotfixFixture.NONE_MANIFEST.replace("\"restart\": \"none\"", "\"restart\": \"required\"");
      Path bundle =
          f.build(
              f.bundleDir(
                  "restart-script",
                  manifest,
                  Map.of("payload/" + HotfixFixture.SCRIPT, HotfixFixture.SCRIPT_BYTES)));
      assertThat(f.run(f.ops().planApply(bundle, SIGNED), "r-apply"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      f.fake.platform.controller.events.clear();

      Plan plan = f.ops().planRollback(HotfixFixture.ID, PLAIN);

      assertThat(HotfixFixture.ids(plan))
          .containsExactly(
              "stop-service",
              "restore-snapshot",
              "start-service",
              "wait-for-server",
              "record-rolled-back");
      assertThat(plan.summary().serviceRestart()).isTrue();
      assertThat(f.run(plan, "r-rollback")).isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.fake.platform.controller.events).containsExactly("stop", "start");
    }
  }

  @Test
  void should_refuse_rollback_when_id_unknown_or_not_installed() throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      assertThatThrownBy(() -> f.ops().planRollback("JRS-1.0.0-HF-9999", PLAIN))
          .isInstanceOf(HotfixException.class)
          .hasMessageContaining("unknown hotfix");
      assertThat(f.run(f.ops().planApply(f.buildWebInf(), SIGNED), "r-apply"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.run(f.ops().planRollback(HotfixFixture.ID, PLAIN), "r-rollback"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      assertThatThrownBy(() -> f.ops().planRollback(HotfixFixture.ID, PLAIN))
          .isInstanceOf(HotfixException.class)
          .hasMessageContaining("not installed");
    }
  }

  @Test
  void should_refuse_rollback_when_later_hotfix_owns_same_file() throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      installBoth(f);
      assertThatThrownBy(() -> f.ops().planRollback(HotfixFixture.ID, PLAIN))
          .isInstanceOf(HotfixException.class)
          .hasMessageContaining("blocked by later hotfixes")
          .hasMessageContaining(HotfixFixture.ID2);
      assertThat(HotfixFixture.ids(f.ops().planRollback(HotfixFixture.ID2, PLAIN)))
          .contains("restore-snapshot");
    }
  }

  @Test
  void should_roll_back_newest_first_and_restore_originals_when_cascade() throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      String oldFoo = f.sha(HotfixFixture.FOO);
      installBoth(f);
      assertThat(Files.readString(f.target(HotfixFixture.FOO))).isEqualTo(HotfixFixture.NEWER_FOO);

      Plan plan = f.ops().planRollback(HotfixFixture.ID, CASCADE);
      assertThat(plan.byPhase().keySet())
          .containsExactly("rollback:" + HotfixFixture.ID2, "rollback:" + HotfixFixture.ID);
      assertThat(HotfixFixture.ids(plan))
          .containsExactly(
              "stop-service:" + HotfixFixture.ID2,
              "restore-snapshot:" + HotfixFixture.ID2,
              "start-service:" + HotfixFixture.ID2,
              "wait-for-server:" + HotfixFixture.ID2,
              "record-rolled-back:" + HotfixFixture.ID2,
              "stop-service:" + HotfixFixture.ID,
              "restore-snapshot:" + HotfixFixture.ID,
              "start-service:" + HotfixFixture.ID,
              "wait-for-server:" + HotfixFixture.ID,
              "record-rolled-back:" + HotfixFixture.ID);
      assertThat(f.run(plan, "r-cascade")).isInstanceOf(RunOutcome.Succeeded.class);
      assertThat(f.sha(HotfixFixture.FOO)).isEqualTo(oldFoo);
      assertThat(f.target(HotfixFixture.FOO_OLDER)).exists();
      assertThat(f.target(HotfixFixture.BAR)).exists();
      assertThat(f.target(HotfixFixture.FIX)).doesNotExist();
      assertThat(f.store().installedHotfixes()).isEmpty();
    }
  }

  /** GA review #41: recovery rebuilds the cascade from the stored chain, not from the ledger. */
  @Test
  void should_rebuild_the_same_cascade_plan_from_the_stored_chain_after_it_ran()
      throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      installBoth(f);
      Plan original = f.ops().planRollback(HotfixFixture.ID, CASCADE);
      java.util.List<String> chain = f.ops().rollbackChain(HotfixFixture.ID, CASCADE);
      assertThat(chain).containsExactly(HotfixFixture.ID2, HotfixFixture.ID);
      assertThat(f.run(original, "r-cascade")).isInstanceOf(RunOutcome.Succeeded.class);

      // the interrupted run changed the ledger: recomputing no longer finds the hotfix installed
      assertThatThrownBy(() -> f.ops().planRollback(HotfixFixture.ID, CASCADE))
          .isInstanceOf(HotfixException.class)
          .hasMessageContaining("not installed");
      Plan rebuilt = f.ops().planRollback(HotfixFixture.ID, new RollbackOptions(true, chain));

      assertThat(HotfixFixture.ids(rebuilt)).isEqualTo(HotfixFixture.ids(original));
    }
  }

  @Test
  void should_re_apply_hotfix_when_rollback_fails_after_restore() throws IOException {
    try (HotfixFixture f = HotfixFixture.create(tmp)) {
      assertThat(f.run(f.ops().planApply(f.buildWebInf(), SIGNED), "r-apply"))
          .isInstanceOf(RunOutcome.Succeeded.class);
      Plan plan = f.ops().planRollback(HotfixFixture.ID, PLAIN);
      f.fake.platform.controller.events.clear();
      f.fake.unreachable = true;
      RunOutcome outcome = f.run(plan, "r-rollback");
      assertThat(outcome).isInstanceOf(RunOutcome.RolledBack.class);
      assertThat(((RunOutcome.RolledBack) outcome).cause()).contains("did not answer");
      assertThat(f.fake.platform.controller.events)
          .containsExactly("stop", "start", "stop", "start");
      assertThat(Files.readString(f.target(HotfixFixture.FOO))).isEqualTo(HotfixFixture.NEW_FOO);
      assertThat(f.target(HotfixFixture.FIX)).exists();
      assertThat(f.target(HotfixFixture.BAR)).doesNotExist();
      assertThat(f.target(HotfixFixture.FOO_OLDER)).doesNotExist();
      assertThat(f.store().installedHotfixes()).hasSize(1);
    }
  }

  private static void installBoth(HotfixFixture f) throws IOException {
    assertThat(f.run(f.ops().planApply(f.buildWebInf(), SIGNED), "r-first"))
        .isInstanceOf(RunOutcome.Succeeded.class);
    assertThat(
            f.run(
                f.ops().planApply(f.buildSecond("[\"" + HotfixFixture.ID + "\"]"), SIGNED),
                "r-second"))
        .isInstanceOf(RunOutcome.Succeeded.class);
    assertThat(f.store().installedHotfixes()).hasSize(2);
  }
}
