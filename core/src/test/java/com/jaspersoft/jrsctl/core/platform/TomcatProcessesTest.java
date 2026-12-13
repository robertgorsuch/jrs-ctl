package com.jaspersoft.jrsctl.core.platform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** GA review #393: only a Tomcat JVM counts as the running Tomcat, not a tail of its log. */
class TomcatProcessesTest {

  @Test
  void should_not_take_tail_or_less_of_a_catalina_file_for_a_tomcat_when_scanning() {
    assertThat(
            TomcatProcesses.describe(
                10, "tail -f /opt/jrs/apache-tomcat/logs/catalina.out", "/usr/bin/tail"))
        .isEmpty();
    assertThat(
            TomcatProcesses.describe(11, "less /opt/jrs/apache-tomcat/logs/catalina.log", "less"))
        .isEmpty();
    assertThat(TomcatProcesses.describe(12, "vi /opt/jrs/apache-tomcat/bin/catalina.sh", "vi"))
        .isEmpty();
  }

  @Test
  void should_recognise_a_tomcat_jvm_when_it_carries_catalina_home() {
    var found =
        TomcatProcesses.describe(
            20,
            "/usr/bin/java -Dcatalina.home=/opt/jrs/apache-tomcat -Dcatalina.base=/opt/jrs/apache-tomcat"
                + " org.apache.catalina.startup.Bootstrap start",
            "/usr/bin/java");

    assertThat(found).isPresent();
    assertThat(found.get().catalinaHome()).isPresent();
  }

  @Test
  void should_recognise_a_tomcat_jvm_when_only_the_main_class_names_it() {
    assertThat(
            TomcatProcesses.describe(
                21, "java -cp bootstrap.jar org.apache.catalina.startup.Bootstrap start", "java"))
        .isPresent();
  }
}
