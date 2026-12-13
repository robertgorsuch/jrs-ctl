package com.jaspersoft.jrsctl.ops.hotfix;

import static org.assertj.core.api.Assertions.assertThat;

import com.jaspersoft.jrsctl.core.JrsctlHome;
import com.jaspersoft.jrsctl.core.engine.CancellationToken;
import com.jaspersoft.jrsctl.core.engine.Context;
import com.jaspersoft.jrsctl.core.platform.OperatorPrompt;
import com.jaspersoft.jrsctl.core.platform.Platforms;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** GA review #399: a cascade rollback step id has a colon, which Windows refuses in a file name. */
class SqlProgressTest {

  @TempDir Path tmp;

  @Test
  void should_record_and_read_back_when_the_step_id_contains_a_colon() throws IOException {
    Context ctx =
        new Context(
            "r-20261212-101500-0001",
            new JrsctlHome(tmp),
            Platforms.detect(OperatorPrompt.nonInteractive()),
            new CancellationToken(),
            Map.of());
    SqlProgress progress = SqlProgress.of(ctx, "run-sql-rollback:A");

    progress.start("fix-1.sql");

    assertThat(SqlProgress.of(ctx, "run-sql-rollback:A").started()).containsExactly("fix-1.sql");
  }
}
