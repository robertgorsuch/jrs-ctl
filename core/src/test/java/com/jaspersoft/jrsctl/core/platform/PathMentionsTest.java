package com.jaspersoft.jrsctl.core.platform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PathMentionsTest {

  @Test
  void should_find_the_directory_when_it_stands_on_its_own_as_a_path() {
    assertThat(PathMentions.mentions("java -Dcatalina.home=/opt/tomcat -cp x", "/opt/tomcat"))
        .isTrue();
    assertThat(PathMentions.mentions("java -cp /opt/tomcat/bin/bootstrap.jar", "/opt/tomcat"))
        .isTrue();
    assertThat(PathMentions.mentions("\"C:\\Tomcat 9\\bin\\tomcat9.exe\" //RS", "c:/tomcat 9"))
        .isTrue();
    assertThat(PathMentions.mentions("/opt/tomcat", "/opt/tomcat/")).isTrue();
    assertThat(PathMentions.mentions("-cp a.jar:/opt/tomcat/lib/x.jar", "/opt/tomcat")).isTrue();
  }

  /** GHSA-qm83 group 48: a sibling install that only shares a prefix is not this one. */
  @Test
  void should_not_find_the_directory_when_only_a_prefix_or_suffix_matches() {
    assertThat(PathMentions.mentions("java -Dcatalina.home=/opt/tomcat9 -cp x", "/opt/tomcat"))
        .isFalse();
    assertThat(PathMentions.mentions("java -cp /opt/tomcat-old/bin/bootstrap.jar", "/opt/tomcat"))
        .isFalse();
    assertThat(PathMentions.mentions("java -Dcatalina.home=/srv/opt/tomcat", "/opt/tomcat"))
        .isFalse();
    assertThat(PathMentions.mentions("C:\\Tomcat9\\bin\\tomcat9.exe //RS//x", "C:\\Tomcat"))
        .isFalse();
  }

  @Test
  void should_find_a_later_occurrence_when_the_first_is_only_a_prefix() {
    assertThat(
            PathMentions.mentions(
                "-Dcatalina.base=/opt/tomcat9 -Dcatalina.home=/opt/tomcat", "/opt/tomcat"))
        .isTrue();
  }
}
