package com.jaspersoft.jrsctl.core.engine;

/**
 * States a step passes through during a run; each change is journalled to {@code step_transitions}
 * before the matching event is emitted (spec §6.3). Invariant: {@code SUCCEEDED} is the only state
 * from which a first compensation starts; {@code COMPENSATING} is journalled before each
 * compensation runs, so a crash during it is visible as rollback in progress (a resume is refused
 * and a rollback tries the step again, compensations being idempotent); {@code ROLLED_BACK}, {@code
 * ROLLBACK_FAILED} and {@code SKIPPED} are terminal for the step, and {@code SKIPPED} is written
 * only while rolling back.
 */
public enum StepState {
  PENDING,
  RUNNING,
  SUCCEEDED,
  FAILED,
  COMPENSATING,
  ROLLED_BACK,
  ROLLBACK_FAILED,
  SKIPPED
}
