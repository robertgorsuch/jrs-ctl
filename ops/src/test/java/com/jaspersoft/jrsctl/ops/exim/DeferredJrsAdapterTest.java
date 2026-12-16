package com.jaspersoft.jrsctl.ops.exim;

import static org.assertj.core.api.Assertions.assertThat;

import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * GA review #56: a default method of {@link JrsAdapter} that {@link DeferredJrsAdapter} does not
 * override runs the interface's fallback instead of the real adapter's version, which for the
 * cancel-aware download and upload means Ctrl-C is never seen during the transfer.
 */
class DeferredJrsAdapterTest {

  @Test
  void should_override_every_default_method_of_the_adapter_when_delegating() {
    List<String> missing = new ArrayList<>();
    for (Method m : JrsAdapter.class.getMethods()) {
      if (!m.isDefault() || m.getName().equals("close")) {
        continue; // close() is the caller's to make on the adapter it owns
      }
      boolean forwarded =
          Arrays.stream(DeferredJrsAdapter.class.getDeclaredMethods())
              .anyMatch(
                  d ->
                      d.getName().equals(m.getName())
                          && Arrays.equals(d.getParameterTypes(), m.getParameterTypes()));
      if (!forwarded) {
        missing.add(m.getName() + Arrays.toString(m.getParameterTypes()));
      }
    }
    assertThat(missing).as("defaults DeferredJrsAdapter does not forward").isEmpty();
  }
}
