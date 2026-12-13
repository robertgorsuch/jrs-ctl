package com.jaspersoft.jrsctl.core.platform;

import java.util.Objects;

/**
 * Absolute paths of the Windows system tools jrsctl starts ({@code sc.exe}, {@code reg.exe}, {@code
 * icacls.exe}, {@code fltmc.exe}, {@code chcp.com}). Invariants: every path is {@code
 * %SystemRoot%\System32\<tool>}, never a bare name, because Windows searches the current directory
 * before System32 for a bare name and an elevated run from a folder other users can write would
 * execute a planted binary (GA review, local privilege escalation); the root comes from the {@code
 * SystemRoot} environment variable and falls back to {@code C:\Windows}; a tool that is not there
 * simply fails to start, which is a refusal, not a search of other directories. The result is the
 * same string on every host, so test fakes match it exactly.
 */
public final class WindowsTools {

  private static final String DEFAULT_ROOT = "C:\\Windows";

  private WindowsTools() {}

  /** {@code <SystemRoot>\System32\<exe>} for the running host. */
  public static String path(String exe) {
    return path(exe, System.getenv("SystemRoot"));
  }

  static String path(String exe, String systemRoot) {
    Objects.requireNonNull(exe, "exe");
    if (exe.contains("\\") || exe.contains("/")) {
      throw new IllegalArgumentException("a bare tool name is expected: " + exe);
    }
    String root = systemRoot == null || systemRoot.isBlank() ? DEFAULT_ROOT : systemRoot.strip();
    while (root.length() > 3 && (root.endsWith("\\") || root.endsWith("/"))) {
      root = root.substring(0, root.length() - 1);
    }
    return root + "\\System32\\" + exe;
  }
}
