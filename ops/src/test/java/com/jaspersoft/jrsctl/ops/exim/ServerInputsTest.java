package com.jaspersoft.jrsctl.ops.exim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import org.junit.jupiter.api.Test;

/** GA review #65: a recording answers only what it holds and says so for anything else. */
class ServerInputsTest {

  @Test
  void should_refuse_a_question_the_recording_never_saw() {
    JrsAdapter replay = ServerInputs.parse("{\"exists\":{\"/public\":true}}").replaying();

    assertThat(replay.resourceExists("/public")).isTrue();
    assertThatThrownBy(() -> replay.resourceExists("/other"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("whether /other exists")
        .hasMessageContaining("not recorded");
    assertThatThrownBy(replay::identity).hasMessageContaining("server identity");
    assertThatThrownBy(replay::capabilities).hasMessageContaining("capabilities");
    assertThatThrownBy(replay::listJobs).hasMessageContaining("listJobs");
  }

  @Test
  void should_replay_a_failed_capability_probe_as_a_failure() {
    JrsAdapter replay = ServerInputs.parse("{\"capabilitiesError\":\"probe refused\"}").replaying();

    assertThatThrownBy(replay::capabilities)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("probe refused");
  }
}
