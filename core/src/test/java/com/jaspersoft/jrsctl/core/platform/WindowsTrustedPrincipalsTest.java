package com.jaspersoft.jrsctl.core.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** GHSA-prvv group 129: SYSTEM and Administrators are recognised by SID, in any language. */
class WindowsTrustedPrincipalsTest {

  @Test
  @EnabledOnOs(OS.WINDOWS)
  void should_learn_the_local_names_of_the_well_known_sids_through_icacls() {
    List<ProcessRunner.Result> results = new ArrayList<>();
    List<List<String>> commands = new ArrayList<>();
    ProcessRunner real = new DefaultProcessRunner();
    ProcessRunner recording =
        (request, onLine) -> {
          commands.add(request.command());
          ProcessRunner.Result r = real.run(request, onLine);
          results.add(r);
          return r;
        };

    var names = WindowsFileOps.learnTrustedPrincipals(recording);

    assertThat(commands).hasSize(1);
    assertThat(commands.get(0)).contains("*S-1-5-18:(R)", "*S-1-5-32-544:(R)");
    assertThat(results).singleElement().matches(ProcessRunner.Result::ok);
    assertThat(names).contains("system", "administrators");
  }

  @Test
  void should_fall_back_to_the_english_names_when_icacls_fails() {
    var names =
        WindowsFileOps.learnTrustedPrincipals(
            (request, onLine) -> new ProcessRunner.Result(5, false, java.time.Duration.ZERO));

    assertThat(names).contains("nt authority\\system", "builtin\\administrators");
  }
}
