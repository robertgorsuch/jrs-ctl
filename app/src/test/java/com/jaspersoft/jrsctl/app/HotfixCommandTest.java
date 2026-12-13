package com.jaspersoft.jrsctl.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.jaspersoft.jrsctl.core.JrsctlHome;
import com.jaspersoft.jrsctl.core.engine.RunLock;
import com.jaspersoft.jrsctl.core.engine.TerminalState;
import com.jaspersoft.jrsctl.core.json.Json;
import com.jaspersoft.jrsctl.core.state.AuditActor;
import com.jaspersoft.jrsctl.core.state.HotfixFile;
import com.jaspersoft.jrsctl.core.state.HotfixInstalled;
import com.jaspersoft.jrsctl.core.state.HotfixState;
import com.jaspersoft.jrsctl.core.state.StateStore;
import com.jaspersoft.jrsctl.ops.hotfix.HotfixOperations;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HotfixCommandTest {

  @TempDir Path tmp;

  private FakeHotfixOperations fake;
  private Path home;
  private Path bundle;

  @BeforeEach
  void setUp() throws Exception {
    fake = new FakeHotfixOperations();
    HotfixOps.factory = services -> fake;
    home = Files.createDirectories(tmp.resolve("home"));
    bundle = tmp.resolve("hf.zip");
    Files.writeString(bundle, "zip");
  }

  @AfterEach
  void tearDown() {
    HotfixOps.factory = HotfixOps.DEFAULT_FACTORY;
    Prompter.reset();
  }

  private static String audits(Path home) {
    try (StateStore store = StateStore.open(new JrsctlHome(home), Clock.systemUTC())) {
      StringBuilder sb = new StringBuilder();
      store
          .auditRows(20)
          .forEach(
              a -> sb.append(a.action()).append(' ').append(a.detail().orElse("")).append('\n'));
      return sb.toString();
    }
  }

  /**
   * ADR-0027: an official Jaspersoft package carries no jrsctl signature; interactively the
   * operator confirms its checksum instead of passing a flag, and that answer is audited.
   */
  @Test
  void should_apply_an_official_package_after_the_operator_confirms_the_checksum() {
    fake.official = true;
    fake.signatureValid = false;
    Prompter.override(new java.io.StringReader("y\ny\n"));

    InitCommandTest.Run run = apply();

    assertThat(run.code()).as(run.out() + run.err()).isZero();
    assertThat(run.out())
        .contains("Official Jaspersoft package " + FakeHotfixOperations.ID)
        .contains("SHA-256 " + FakeHotfixOperations.SHA256)
        .contains("Does this match the checksum on the support portal?")
        .contains("Run this plan?");
    assertThat(fake.executed).isNotEmpty();
    assertThat(fake.lastUnsigned)
        .as("#159: a confirmed checksum is not --allow-unsigned")
        .isEqualTo(HotfixOperations.UnsignedAcceptance.CHECKSUM_CONFIRMED);
    assertThat(audits(home))
        .contains("hotfix.apply.official-confirmed")
        .contains(FakeHotfixOperations.SHA256)
        .doesNotContain("hotfix.apply.allow-unsigned");
    assertThat(actors(home)).containsOnly(AuditActor.current());
  }

  private static java.util.Set<String> actors(Path home) {
    try (StateStore store = StateStore.open(new JrsctlHome(home), Clock.systemUTC())) {
      java.util.Set<String> out = new java.util.HashSet<>();
      store.auditRows(20).forEach(a -> out.add(a.actor()));
      return out;
    }
  }

  @Test
  void should_not_apply_an_official_package_when_the_checksum_is_not_confirmed() {
    fake.official = true;
    fake.signatureValid = false;
    Prompter.override(new java.io.StringReader("n\n"));

    InitCommandTest.Run run = apply();

    assertThat(run.code()).isEqualTo(ExitCodes.SIGNATURE_FAILED);
    assertThat(run.err()).contains("checksum not confirmed");
    assertThat(fake.executed).isEmpty();
    assertThat(audits(home)).doesNotContain("official-confirmed");
  }

  @Test
  void should_need_allow_unsigned_for_an_official_package_when_non_interactive() {
    fake.official = true;
    fake.signatureValid = false;

    InitCommandTest.Run refused = apply("--yes");
    InitCommandTest.Run allowed = apply("--plan", "--allow-unsigned");

    assertThat(refused.code()).isEqualTo(ExitCodes.SIGNATURE_FAILED);
    assertThat(refused.err())
        .contains("official Jaspersoft package")
        .contains(FakeHotfixOperations.SHA256)
        .contains("--allow-unsigned")
        .doesNotContain("keys add");
    assertThat(allowed.code()).as(allowed.err()).isZero();
    assertThat(audits(home)).contains("hotfix.apply.allow-unsigned");
  }

  /** GA review group 25: with --json standard output holds JSON documents and nothing else. */
  @Test
  void should_keep_standard_output_json_when_an_official_package_is_applied_with_json()
      throws Exception {
    fake.official = true;
    fake.signatureValid = false;

    InitCommandTest.Run allowed = apply("--yes", "--allow-unsigned", "--json");
    InitCommandTest.Run refused = apply("--yes", "--json");

    assertThat(allowed.code()).as(allowed.err()).isZero();
    for (String line : allowed.out().strip().lines().toList()) {
      assertThat(Json.mapper().readTree(line)).as(line).isNotNull();
    }
    assertThat(allowed.err()).contains("Official Jaspersoft package");
    assertThat(refused.code()).isEqualTo(ExitCodes.SIGNATURE_FAILED);
    JsonNode error = Json.mapper().readTree(refused.out()).get("error");
    assertThat(error.get("exitCode").asInt()).isEqualTo(ExitCodes.SIGNATURE_FAILED);
    assertThat(error.get("remediation").asText()).contains("--allow-unsigned");
  }

  /** Field test 2, H2, H3: the customer path comes first and never mentions manifests or keys. */
  @Test
  void should_lead_the_hotfix_help_with_the_official_package_path() {
    InitCommandTest.Run run = InitCommandTest.run("hotfix", "--help");

    assertThat(run.code()).isZero();
    String help = run.out().replaceAll("\\s+", " "); // picocli wraps the footer at 80 columns
    assertThat(help)
        .contains("jrsctl hotfix apply <package.zip>")
        .contains("from Jaspersoft support apply as downloaded")
        .doesNotContain("manifest");
    assertThat(help.indexOf("as downloaded")).isLessThan(help.indexOf("hotfix-authoring"));
  }

  @Test
  void should_explain_an_empty_ledger() {
    InitCommandTest.Run run =
        InitCommandTest.run("hotfix", "list", "--home", home.toString(), "--no-color", "--ascii");

    assertThat(run.code()).isZero();
    assertThat(run.out())
        .contains("no hotfixes recorded: jrsctl lists the hotfixes it applied itself");
  }

  @Test
  void should_exit_0_from_verify_for_an_official_package() {
    fake.official = true;
    fake.signatureValid = false;

    InitCommandTest.Run run =
        InitCommandTest.run(
            "hotfix",
            "verify",
            bundle.toString(),
            "--home",
            home.toString(),
            "--no-color",
            "--ascii");

    assertThat(run.code()).as(run.out() + run.err()).isZero();
    assertThat(run.out())
        .contains("official Jaspersoft package, no jrsctl signature")
        .contains("official Jaspersoft package " + FakeHotfixOperations.ID + " ok")
        .doesNotContain("x FAIL");
  }

  /** ADR-0030 (issue #99): the command records the package through the operations and says so. */
  @Test
  void should_record_a_hand_applied_package_and_print_what_that_means() throws Exception {
    Path pkg = Files.writeString(tmp.resolve("hotfix-by-hand.zip"), "zip");

    InitCommandTest.Run run =
        InitCommandTest.run(
            "hotfix", "record", pkg.toString(), "--home", home.toString(), "--no-color", "--ascii");

    assertThat(run.code()).isEqualTo(ExitCodes.SUCCESS);
    assertThat(fake.lastRecorded).contains(pkg);
    assertThat(run.out())
        .contains("recorded " + FakeHotfixOperations.ID)
        .contains("cannot be rolled back")
        .contains("will not re-apply");

    InitCommandTest.Run json =
        InitCommandTest.run(
            "hotfix", "record", pkg.toString(), "--json", "--home", home.toString());
    assertThat(json.code()).isEqualTo(ExitCodes.SUCCESS);
    JsonNode doc = documents(json.out()).get(0);
    assertThat(doc.get("origin").asText()).isEqualTo("RECORDED");
    assertThat(doc.get("id").asText()).isEqualTo(FakeHotfixOperations.ID);
  }

  @Test
  void should_show_the_origin_of_each_row_when_listing() throws Exception {
    try (StateStore store = StateStore.open(new JrsctlHome(home), Clock.systemUTC())) {
      store.recordHotfixInstalled(
          new HotfixInstalled(
              "JRSHF-10.0.0-20260730-0457",
              "10.0.0",
              "cumulative hotfix",
              "recorded",
              Optional.empty(),
              HotfixState.INSTALLED,
              Instant.parse("2026-09-02T10:00:00Z"),
              HotfixInstalled.Origin.RECORDED),
          List.of());
      store.recordHotfixInstalled(
          new HotfixInstalled(
              FakeHotfixOperations.ID,
              "1",
              FakeHotfixOperations.TITLE,
              "r-1",
              Optional.of("snap-1"),
              HotfixState.INSTALLED,
              Instant.parse("2026-09-01T10:00:00Z")),
          List.of());
      fake.installed = store.hotfixes();
    }

    InitCommandTest.Run run =
        InitCommandTest.run("hotfix", "list", "--home", home.toString(), "--no-color", "--ascii");

    assertThat(run.code()).isEqualTo(ExitCodes.SUCCESS);
    assertThat(run.out()).contains("ORIGIN").contains("recorded (by hand)").contains("jrsctl");

    InitCommandTest.Run json =
        InitCommandTest.run("hotfix", "list", "--json", "--home", home.toString());
    List<JsonNode> rows = documents(json.out());
    assertThat(rows).hasSize(2);
    assertThat(rows)
        .extracting(r -> r.get("origin").asText())
        .containsExactlyInAnyOrder("JRSCTL", "RECORDED");
  }

  private InitCommandTest.Run apply(String... extra) {
    List<String> args = new ArrayList<>(List.of("hotfix", "apply", bundle.toString()));
    args.addAll(List.of(extra));
    args.addAll(List.of("--home", home.toString(), "--no-color", "--ascii"));
    return InitCommandTest.run(args.toArray(String[]::new));
  }

  static List<JsonNode> documents(String text) throws Exception {
    List<JsonNode> docs = new ArrayList<>();
    try (MappingIterator<JsonNode> it = Json.mapper().readerFor(JsonNode.class).readValues(text)) {
      while (it.hasNext()) {
        docs.add(it.next());
      }
    }
    return docs;
  }

  @Test
  void should_print_phases_and_steps_and_exit_0_without_running_when_plan_flag_given()
      throws Exception {
    InitCommandTest.Run run = apply("--plan");

    assertThat(run.code()).as(run.out() + run.err()).isZero();
    assertThat(run.out())
        .contains("Plan  hotfix.apply  " + FakeHotfixOperations.ID)
        .contains("  verify")
        .contains("  backup")
        .contains("  apply")
        .contains("  record")
        .contains("01  Verify signature")
        .contains("06  Record installed")
        .contains("! no service restart needed")
        .contains("Fingerprint  sha256:")
        .contains("nothing has changed");
    assertThat(fake.executed).isEmpty();
    try (StateStore store = StateStore.open(new JrsctlHome(home), Clock.systemUTC())) {
      assertThat(store.loadPlan(fake.lastPlanId)).isPresent();
      assertThat(store.loadPlan(fake.lastPlanId).get().operation()).isEqualTo("hotfix.apply");
      assertThat(store.runs(10)).isEmpty();
    }
  }

  @Test
  void should_run_every_step_and_print_ok_lines_when_yes_given() throws Exception {
    InitCommandTest.Run run = apply("--yes");

    assertThat(run.code()).as(run.out() + run.err()).isZero();
    assertThat(fake.executed).containsExactlyElementsOf(FakeHotfixOperations.APPLY_STEPS);
    assertThat(run.out())
        .contains("OK    01  Verify signature")
        .contains("OK    06  Record installed")
        .contains("succeeded");
    try (StateStore store = StateStore.open(new JrsctlHome(home), Clock.systemUTC())) {
      assertThat(store.runs(10)).hasSize(1);
      assertThat(store.runs(10).get(0).terminalState()).contains(TerminalState.SUCCEEDED);
      assertThat(store.loadPlan(fake.applyPlanIds.get(0)).get().consumedByRunId())
          .contains(store.runs(10).get(0).runId());
    }
  }

  @Test
  void should_print_outcome_block_and_exit_3_when_a_step_fails() {
    fake.failStep = Optional.of("atomic-swap");

    InitCommandTest.Run run = apply("--yes");

    assertThat(run.code()).as(run.out() + run.err()).isEqualTo(ExitCodes.FAILED_ROLLED_BACK);
    assertThat(run.out())
        .contains("FAIL  05  Atomic swap")
        .contains("UNDO  05  Atomic swap")
        .contains("UNDO  04  Stage files")
        .contains("rolled back to phase apply")
        .contains("step")
        .contains("cause")
        .contains("simulated failure of atomic-swap")
        .contains("affected")
        .contains("backup")
        .contains("snap-1")
        .contains("next")
        .contains("inspect the fake and retry");
    assertThat(fake.compensated).containsExactly("atomic-swap", "stage-files");
  }

  @Test
  void should_emit_parseable_event_lines_and_final_outcome_when_json_given() throws Exception {
    InitCommandTest.Run run = apply("--yes", "--json");

    assertThat(run.code()).as(run.out() + run.err()).isZero();
    List<JsonNode> docs = documents(run.out());
    assertThat(docs.get(0).get("planId").asText()).isEqualTo(fake.applyPlanIds.get(0));
    assertThat(docs.get(0).get("steps")).hasSize(6);
    List<String> types = new ArrayList<>();
    for (JsonNode d : docs.subList(1, docs.size() - 1)) {
      types.add(d.get("type").asText());
    }
    assertThat(types).contains("PlanCreated", "StepRunning", "StepSucceeded", "RunSucceeded");
    JsonNode last = docs.get(docs.size() - 1);
    assertThat(last.get("outcome").get("type").asText()).isEqualTo("Succeeded");
    assertThat(last.get("outcome").get("exitCode").asInt()).isZero();
  }

  @Test
  void should_exit_8_and_name_recover_command_when_a_run_is_pending() {
    try (StateStore store = StateStore.open(new JrsctlHome(home), Clock.systemUTC())) {
      store.recordRunStart("r-pending", "hotfix.apply", Optional.empty(), Instant.now());
    }

    InitCommandTest.Run run = apply("--yes");

    assertThat(run.code()).isEqualTo(ExitCodes.RECOVERY_REQUIRED);
    assertThat(run.err())
        .contains("r-pending")
        .contains("jrsctl runs recover r-pending --resume")
        .contains("jrsctl runs recover r-pending --rollback")
        .contains("jrsctl runs abandon r-pending");
    assertThat(fake.executed).isEmpty();
  }

  @Test
  void should_exit_9_and_name_holder_when_run_lock_is_held() {
    try (RunLock held = new RunLock(new JrsctlHome(home), "r-other", Instant.now())) {
      InitCommandTest.Run run = apply("--yes");

      assertThat(run.code()).as(run.out() + run.err()).isEqualTo(ExitCodes.LOCK_HELD);
      assertThat(run.err()).contains("r-other").contains("pid");
      assertThat(fake.executed).isEmpty();
    }
  }

  /**
   * #351: the run lock is the run's first act, so a lock file that cannot be opened is a refusal
   * (exit 2, nothing ran), not the rollback-incomplete 4 an unmapped exception after the run
   * started used to get.
   */
  @Test
  void should_exit_2_with_a_remedy_when_the_run_lock_cannot_be_taken() throws Exception {
    Files.createDirectories(new JrsctlHome(home).runLock());

    InitCommandTest.Run run = apply("--yes");

    assertThat(run.code()).as(run.out() + run.err()).isEqualTo(ExitCodes.PRECHECK_FAILED);
    assertThat(run.err()).contains("is a folder, not a file").contains("nothing was changed");
    assertThat(run.err()).doesNotContain("unexpected").doesNotContain("stack trace");
    assertThat(fake.executed).isEmpty();
  }

  /** Review finding 4.4: {@code --non-interactive} never confirms; only {@code --yes} does. */
  @Test
  void should_exit_2_without_running_when_non_interactive_and_yes_not_given() {
    InitCommandTest.Run run = apply("--non-interactive");

    assertThat(run.code()).isEqualTo(ExitCodes.PRECHECK_FAILED);
    assertThat(run.err()).contains("--yes");
    assertThat(fake.executed).isEmpty();
  }

  /**
   * Review finding 4.4: with stdout piped there is no console, but the operator is still there; the
   * question goes to stdout and the answer comes from stdin instead of a refusal with exit 2.
   */
  @Test
  void should_ask_on_stdin_and_not_run_when_the_answer_is_no() {
    InitCommandTest.Run run = withStdin("n\n", () -> apply());

    assertThat(run.code()).isEqualTo(ExitCodes.SUCCESS);
    assertThat(run.out()).contains("Run this plan?").contains("not run; nothing has changed");
    assertThat(fake.executed).isEmpty();
  }

  @Test
  void should_ask_on_stdin_and_run_when_the_answer_is_yes() {
    InitCommandTest.Run run = withStdin("y\n", () -> apply());

    assertThat(run.code()).isEqualTo(ExitCodes.SUCCESS);
    assertThat(fake.executed).isNotEmpty();
  }

  /**
   * The answer to the prompt can come minutes after the plan was shown. The fingerprint is
   * recomputed after it, so a server or file that moved in between is refused with exit 2 and
   * nothing runs (assessment item E2). The fake's server string is part of its fingerprint; a stdin
   * that changes it before yielding "y" models exactly that.
   */
  @Test
  void should_refuse_with_exit_2_and_run_nothing_when_the_inputs_change_while_the_prompt_waits() {
    java.io.InputStream saved = System.in;
    System.setIn(
        new java.io.FilterInputStream(
            new java.io.ByteArrayInputStream(
                "y\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
          @Override
          public int read() throws java.io.IOException {
            fake.server = "8.2.1 PRO";
            return super.read();
          }

          @Override
          public int read(byte[] b, int off, int len) throws java.io.IOException {
            fake.server = "8.2.1 PRO";
            return super.read(b, off, len);
          }
        });
    InitCommandTest.Run run;
    try {
      run = apply();
    } finally {
      System.setIn(saved);
    }

    assertThat(run.code()).isEqualTo(ExitCodes.PRECHECK_FAILED);
    assertThat(run.out()).contains("inputs changed since planning").contains("nothing changed");
    assertThat(fake.executed).isEmpty();
  }

  @Test
  void should_treat_end_of_stdin_as_no_and_not_run() {
    InitCommandTest.Run run = withStdin("", () -> apply());

    assertThat(run.code()).isEqualTo(ExitCodes.SUCCESS);
    assertThat(fake.executed).isEmpty();
  }

  private static InitCommandTest.Run withStdin(
      String text, java.util.function.Supplier<InitCommandTest.Run> body) {
    java.io.InputStream saved = System.in;
    System.setIn(
        new java.io.ByteArrayInputStream(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    try {
      return body.get();
    } finally {
      System.setIn(saved);
    }
  }

  @Test
  void should_exit_7_when_verify_report_is_not_ok() throws Exception {
    fake.hashesValid = false;
    InitCommandTest.Run bad =
        InitCommandTest.run(
            "hotfix",
            "verify",
            bundle.toString(),
            "--home",
            home.toString(),
            "--no-color",
            "--ascii");
    fake.hashesValid = true;
    InitCommandTest.Run good =
        InitCommandTest.run(
            "hotfix", "verify", bundle.toString(), "--home", home.toString(), "--json");

    assertThat(bad.code()).isEqualTo(ExitCodes.SIGNATURE_FAILED);
    assertThat(bad.out()).contains("x FAIL").contains("hashes").contains("rejected");
    assertThat(good.code()).isZero();
    JsonNode report = Json.mapper().readTree(good.out());
    assertThat(report.get("signatureValid").asBoolean()).isTrue();
    assertThat(report.get("manifestId").asText()).isEqualTo(FakeHotfixOperations.ID);
  }

  @Test
  void should_refuse_unsigned_bundle_unless_allow_unsigned_given() {
    fake.signatureValid = false;

    InitCommandTest.Run refused = apply("--yes");
    InitCommandTest.Run allowed = apply("--plan", "--allow-unsigned");

    assertThat(refused.code()).isEqualTo(ExitCodes.SIGNATURE_FAILED);
    assertThat(refused.err()).contains("--allow-unsigned");
    assertThat(allowed.code()).as(allowed.err()).isZero();
    assertThat(fake.lastAllowUnsigned).isTrue();
    try (StateStore store = StateStore.open(new JrsctlHome(home), Clock.systemUTC())) {
      assertThat(store.auditRows(10))
          .anyMatch(a -> a.action().equals("hotfix.apply.allow-unsigned"));
    }
  }

  /** GA review group 24: a signature that is present and fails is never waived, exit 7. */
  @Test
  void
      should_exit_7_and_not_audit_an_override_when_a_present_signature_fails_with_allow_unsigned() {
    fake.signatureValid = false;
    fake.signaturePresent = true;
    fake.planFailure =
        Optional.of(
            new com.jaspersoft.jrsctl.ops.hotfix.HotfixException(
                com.jaspersoft.jrsctl.ops.hotfix.HotfixException.SIGNATURE,
                "the bundle signature verifies against no trusted key",
                "add the signer's public key with `jrsctl keys add <name> <file>`"));

    InitCommandTest.Run run = apply("--yes", "--allow-unsigned");

    assertThat(run.code()).as(run.err()).isEqualTo(ExitCodes.SIGNATURE_FAILED);
    assertThat(run.err()).contains("jrsctl keys add");
    assertThat(audits(home)).doesNotContain("hotfix.apply.allow-unsigned");
  }

  @Test
  void should_not_offer_allow_unsigned_when_a_present_signature_fails() {
    fake.signatureValid = false;
    fake.signaturePresent = true;

    InitCommandTest.Run run = apply("--yes");

    assertThat(run.code()).isEqualTo(ExitCodes.SIGNATURE_FAILED);
    assertThat(run.err()).contains("keys add").doesNotContain("or pass --allow-unsigned");
  }

  @Test
  void should_exit_2_with_the_remediation_when_planning_raises_a_hotfix_refusal() {
    fake.planFailure =
        Optional.of(
            new com.jaspersoft.jrsctl.ops.hotfix.HotfixException(
                com.jaspersoft.jrsctl.ops.hotfix.HotfixException.PRECHECK,
                "manifest is not valid",
                "obtain a bundle with a valid manifest"));

    InitCommandTest.Run run = apply("--yes");

    assertThat(run.code()).isEqualTo(ExitCodes.PRECHECK_FAILED);
    assertThat(run.err()).contains("manifest is not valid").contains("obtain a bundle");
  }

  @Test
  void should_exit_2_when_planning_fails() {
    fake.planFailure = Optional.of(new IllegalStateException("manifest.json is missing"));

    InitCommandTest.Run run = apply("--yes");

    assertThat(run.code()).isEqualTo(ExitCodes.PRECHECK_FAILED);
    assertThat(run.err()).contains("manifest.json is missing");
  }

  @Test
  void should_list_installed_hotfixes_with_file_counts_when_json_given() throws Exception {
    HotfixInstalled installed =
        new HotfixInstalled(
            FakeHotfixOperations.ID,
            "1",
            FakeHotfixOperations.TITLE,
            "r-1",
            Optional.of("snap-1"),
            HotfixState.INSTALLED,
            Instant.parse("2026-09-01T10:00:00Z"));
    try (StateStore store = StateStore.open(new JrsctlHome(home), Clock.systemUTC())) {
      store.recordHotfixInstalled(
          installed,
          List.of(
              new HotfixFile(
                  installed.id(), Path.of("a.js"), "replace", Optional.of("x"), Optional.of("y")),
              new HotfixFile(
                  installed.id(), Path.of("b.txt"), "add", Optional.empty(), Optional.of("z"))));
    }
    fake.installed = List.of(installed);

    InitCommandTest.Run json =
        InitCommandTest.run("hotfix", "list", "--json", "--home", home.toString());
    InitCommandTest.Run text =
        InitCommandTest.run("hotfix", "list", "--home", home.toString(), "--no-color", "--ascii");

    assertThat(json.code()).isZero();
    JsonNode rows = Json.mapper().readTree(json.out());
    assertThat(rows.get(0).get("id").asText()).isEqualTo(FakeHotfixOperations.ID);
    assertThat(rows.get(0).get("state").asText()).isEqualTo("INSTALLED");
    assertThat(rows.get(0).get("files").asInt()).isEqualTo(2);
    assertThat(text.out()).contains(FakeHotfixOperations.ID).contains("INSTALLED").contains("2");
  }

  @Test
  void should_show_rollback_plan_and_exit_0_when_plan_flag_given() {
    InitCommandTest.Run run =
        InitCommandTest.run(
            "hotfix",
            "rollback",
            FakeHotfixOperations.ID,
            "--cascade",
            "--plan",
            "--home",
            home.toString(),
            "--no-color",
            "--ascii");

    assertThat(run.code()).as(run.out() + run.err()).isZero();
    assertThat(run.out()).contains("Plan  hotfix.rollback").contains("01  Restore snapshot");
    assertThat(fake.lastRollbackId).contains(FakeHotfixOperations.ID);
    assertThat(fake.lastCascade).isTrue();
    assertThat(fake.executed).isEmpty();
  }

  @Test
  void should_write_bundle_and_exit_0_when_build_given_valid_key_reference() {
    Path out = tmp.resolve("built.zip");
    InitCommandTest.Run run =
        InitCommandTest.run(
            "hotfix",
            "build",
            tmp.toString(),
            "--key",
            "file:" + tmp.resolve("k.key"),
            "--out",
            out.toString(),
            "--home",
            home.toString());
    InitCommandTest.Run badRef =
        InitCommandTest.run(
            "hotfix",
            "build",
            tmp.toString(),
            "--key",
            "nope",
            "--out",
            out.toString(),
            "--home",
            home.toString());

    assertThat(run.code()).as(run.err()).isZero();
    assertThat(run.out()).contains("wrote ");
    assertThat(out).exists();
    assertThat(badRef.code()).isEqualTo(ExitCodes.USAGE);
  }
}
