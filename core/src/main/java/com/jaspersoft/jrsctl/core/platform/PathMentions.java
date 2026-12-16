package com.jaspersoft.jrsctl.core.platform;

import java.util.Locale;

/**
 * Finds a directory named inside free text such as a process command line or a service definition
 * (GHSA-qm83, GA review group 48). Invariants: the comparison ignores case and treats {@code /} and
 * {@code \} alike, as Windows does; a match counts only when it stands on its own as a path, so the
 * character before it is the start of the text or a delimiter (blank, quote, {@code =}, {@code ;},
 * {@code :}, {@code ,}, {@code (}, {@code [}) and the character after it is the end of the text, a
 * separator or a delimiter. {@code /opt/tomcat} is therefore found in {@code
 * -Dcatalina.home=/opt/tomcat} and in {@code /opt/tomcat/bin/bootstrap.jar}, never in {@code
 * /opt/tomcat9} or {@code /srv/opt/tomcat}.
 */
public final class PathMentions {

  private static final String BEFORE = " \t\"'=;:,([";
  private static final String AFTER = " \t\"'=;:,)]\\";

  private PathMentions() {}

  /** True when {@code text} names {@code dir}, or a path beneath it, at path boundaries. */
  public static boolean mentions(String text, String dir) {
    String path = fold(dir);
    while (path.length() > 1 && path.endsWith("\\")) {
      path = path.substring(0, path.length() - 1);
    }
    if (path.isEmpty()) {
      return false;
    }
    String haystack = fold(text);
    for (int at = haystack.indexOf(path); at >= 0; at = haystack.indexOf(path, at + 1)) {
      int end = at + path.length();
      boolean startOk = at == 0 || BEFORE.indexOf(haystack.charAt(at - 1)) >= 0;
      boolean endOk = end == haystack.length() || AFTER.indexOf(haystack.charAt(end)) >= 0;
      if (startOk && endOk) {
        return true;
      }
    }
    return false;
  }

  private static String fold(String s) {
    return s.replace('/', '\\').toLowerCase(Locale.ROOT);
  }
}
