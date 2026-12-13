package com.jaspersoft.jrsctl.core.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** A system tool is started by absolute System32 path, never by a name Windows would search for. */
class WindowsToolsTest {

  @Test
  void should_resolve_under_system32_of_the_system_root_when_the_root_is_given() {
    assertThat(WindowsTools.path("sc.exe", "D:\\Win")).isEqualTo("D:\\Win\\System32\\sc.exe");
    assertThat(WindowsTools.path("icacls.exe", "D:\\Win\\"))
        .isEqualTo("D:\\Win\\System32\\icacls.exe");
  }

  @Test
  void should_fall_back_to_c_windows_when_the_root_is_missing_or_blank() {
    assertThat(WindowsTools.path("reg.exe", null)).isEqualTo("C:\\Windows\\System32\\reg.exe");
    assertThat(WindowsTools.path("fltmc.exe", "  ")).isEqualTo("C:\\Windows\\System32\\fltmc.exe");
  }

  @Test
  void should_refuse_a_name_that_already_carries_a_directory() {
    assertThatThrownBy(() -> WindowsTools.path("..\\evil.exe", "C:\\Windows"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WindowsTools.path("sub/x.exe", "C:\\Windows"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void should_always_be_absolute_when_resolved_on_the_running_host() {
    assertThat(WindowsTools.path("sc.exe")).matches("(?i)[a-z]:\\\\.+\\\\System32\\\\sc\\.exe");
  }
}
