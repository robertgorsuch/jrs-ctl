package com.jaspersoft.jrsctl.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jaspersoft.jrsctl.core.engine.Plan;
import com.jaspersoft.jrsctl.core.event.Event;
import com.jaspersoft.jrsctl.core.redact.Redactor;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The JSON event stream stays valid JSON whatever the values hold (GA review group 14). */
class ProgressRendererJsonTest {

  @Test
  void should_emit_valid_json_with_the_secret_masked_when_an_event_holds_secret_shaped_text()
      throws Exception {
    StringWriter sink = new StringWriter();
    PrintWriter out = new PrintWriter(sink);
    Plan plan = new Plan("p-1", List.of(), null, null);
    ProgressRenderer renderer =
        new ProgressRenderer(plan, out, new Ansi(false, false), new Redactor(), true);
    // XML attribute and header shapes that the text rules mask up to the closing quote or line end
    String id = "<Resource password=\"<DB_PASSWORD>\" a=\"b\"/> Authorization: Bearer <API_TOKEN>";

    renderer.emit(new Event.StepSucceeded(Instant.EPOCH, "r-1", Optional.of(id), "phase", 5));

    JsonNode parsed = new ObjectMapper().readTree(sink.toString().strip());
    assertThat(parsed.toString()).doesNotContain("<DB_PASSWORD>").doesNotContain("<API_TOKEN>");
  }
}
