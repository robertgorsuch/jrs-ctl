package com.jaspersoft.jrsctl.ops.hotfix;

import com.jaspersoft.jrsctl.core.state.AuditEntry;
import com.jaspersoft.jrsctl.core.state.HotfixInstalled;
import com.jaspersoft.jrsctl.core.state.HotfixState;
import com.jaspersoft.jrsctl.core.state.StateStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Official cumulative packages replace one another: a later {@code JRSHF-<release>-<date>-<time>}
 * of the same release supersedes an installed earlier one (GA review group 22). Invariants: only
 * ids of that derived form, of one release, are related, newer by date and time; the supersession
 * is recorded as an audit row naming both ids, which is how a rollback of the later package finds
 * the earlier one to restore; nothing here touches files.
 */
final class CumulativeChain {

  static final String AUDIT_SUPERSEDED = "hotfix.superseded-by-cumulative";

  private static final Pattern ID = Pattern.compile("^JRSHF-(.+)-([0-9]{8})-([0-9]{4})$");

  private CumulativeChain() {}

  /** True when {@code newer} is a later cumulative of the release {@code older} belongs to. */
  static boolean supersedes(String newer, String older) {
    Matcher n = ID.matcher(Objects.requireNonNull(newer, "newer"));
    Matcher o = ID.matcher(Objects.requireNonNull(older, "older"));
    return n.matches()
        && o.matches()
        && n.group(1).equals(o.group(1))
        && (n.group(2) + n.group(3)).compareTo(o.group(2) + o.group(3)) > 0;
  }

  /** Marks every installed earlier cumulative SUPERSEDED, with an audit row each. */
  static List<String> supersedeEarlier(StateStore store, String actor, String id, String runId) {
    List<String> done = new ArrayList<>();
    for (HotfixInstalled h : store.installedHotfixes()) {
      if (h.state() == HotfixState.INSTALLED && supersedes(id, h.id())) {
        store.updateHotfixState(h.id(), HotfixState.SUPERSEDED);
        store.audit(actor, AUDIT_SUPERSEDED, h.id() + " by " + id + " in run " + runId);
        done.add(h.id());
      }
    }
    return done;
  }

  /**
   * The earlier cumulatives {@code id} superseded, per the audit rows, that are still SUPERSEDED.
   */
  static List<String> supersededBy(StateStore store, String id) {
    List<String> out = new ArrayList<>();
    String suffix = " by " + id + " in run ";
    for (AuditEntry e : store.auditRows(Integer.MAX_VALUE)) {
      String detail = e.detail().orElse("");
      int at = detail.indexOf(suffix);
      if (AUDIT_SUPERSEDED.equals(e.action()) && at > 0) {
        String old = detail.substring(0, at);
        if (!out.contains(old)
            && store.hotfix(old).filter(h -> h.state() == HotfixState.SUPERSEDED).isPresent()) {
          out.add(old);
        }
      }
    }
    return out;
  }

  /** Puts the earlier cumulatives {@code id} superseded back to INSTALLED; returns their ids. */
  static List<String> restoreEarlier(StateStore store, String id) {
    List<String> restored = supersededBy(store, id);
    restored.forEach(old -> store.updateHotfixState(old, HotfixState.INSTALLED));
    return restored;
  }
}
