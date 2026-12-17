package com.jaspersoft.jrsctl.core.redact;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.jaspersoft.jrsctl.core.secrets.Secret;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes secrets from any text that leaves the process (spec §5.8). Two mechanisms: values
 * {@linkplain #register registered} at runtime are replaced in their raw, standard Base64 (padded
 * and unpadded), URL-encoded and JSON-string-escaped forms, and well-known patterns ({@code
 * password=}, {@code Authorization:}, {@code JSESSIONID=}, {@code Bearer <token>}, keystore
 * passwords, a 1.x console token) are masked even when nobody registered the value. Invariants:
 * thread-safe; longer values are replaced before shorter ones so a secret that contains another is
 * never left half-masked; replacement repeats until no registered form remains, so a mask boundary
 * can never re-create a secret; values shorter than four characters are ignored because masking
 * them would destroy the surrounding text. A value made only of letters (a word such as {@code
 * postgres}) is masked in its raw form only where it stands alone, not where a letter, digit or
 * underscore touches it, so {@code org.postgresql} and {@code jdbc:postgresql:} stay readable and
 * the mask does not spell out what it hides (issue #199); any other value, and every encoded form,
 * is masked wherever it occurs. Registered values are held as strings for matching, which is the
 * one place the process keeps a secret in immutable memory; the set is never exposed. A JSON
 * document is masked as a tree before it is serialised ({@link #redact(JsonNode)}, {@link
 * #redactJson}), never by running the text rules over its serialised form (#369).
 */
public final class Redactor {

  public static final String MASK = "[redacted]";
  public static final int MIN_LENGTH = 4;

  private static final int MAX_PASSES = 4;
  private static final Redactor GLOBAL = new Redactor();

  /**
   * A value after a secret key in plain text: a quoted string or a bare run, backslashes included.
   * These rules see raw text only; JSON documents are masked value by value through {@link
   * #redact(JsonNode)} before they are written, so no rule has to understand JSON escapes (2.9.1
   * tried that and masked plain-text values only up to a backslash, review of #369). A quoted value
   * ends on its own line, and a quote left open is masked as a bare run, so it cannot reach across
   * a line break to the next line's quote and leave that line's value in clear text.
   */
  private static final String QUOTED_OR_BARE =
      "(\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'|[\"']?[^\\s&;,\"']+)";

  /** The words that name a secret, as the start of a {@code key=value} rule. */
  private static final String SECRET_WORDS =
      "(?:password|passwd|keystorepasswd|keystorepass|truststorepass|storepass|keypass"
          + "|console\\.token)";

  /** A word in an XML name that marks the element's text or the property's value as secret. */
  private static final String XML_SECRET_WORDS =
      "(?:password|passwd|keystorepass|truststorepass|storepass|keypass)";

  /**
   * A JSON field whose name ends in a secret word (also {@code Authorization} and {@code
   * JSESSIONID}), optionally followed by {@code .escapeXML}; its text value is masked whole. {@code
   * passwordRef}, {@code passwords} and {@code password.strategy} do not match.
   */
  private static final Pattern SECRET_FIELD =
      Pattern.compile(
          "(?i).*(?:password|passwd|keystorepasswd|storepass|keypass|console\\.token"
              + "|authorization|jsessionid)(?:\\.escapexml)?");

  private static final ObjectMapper JSON = new ObjectMapper();

  private static final List<Pattern> KEY_VALUE_RULES =
      List.of(
          // key=value / key: value, also as a quoted JSON key; password.escapeXML
          // (js.jdbc.properties, issue #369) holds the same secret, but no other dotted suffix
          // does: password.strategy=modern must stay readable
          Pattern.compile(
              "(?i)(" + SECRET_WORDS + "(?:\\.escapeXML)?[\"']?\\s*[=:]\\s*)" + QUOTED_OR_BARE),
          // keytool style: -storepass x -keypass y
          Pattern.compile("(?i)((?:keystorepasswd|storepass|keypass)\\s+)" + QUOTED_OR_BARE),
          Pattern.compile("(?i)((?:JSESSIONID)[\"']?\\s*[=:]\\s*)([^\\s;,\"']+)"),
          Pattern.compile("(?i)(authorization[\"']?\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^\\r\\n]+)"),
          Pattern.compile("(?i)(\\bBearer\\s+)([A-Za-z0-9\\-._~+/]+=*)"),
          // GHSA-p493 group 53: XML-held secrets in configuration diffs. A Spring property
          // <property name="...password..." value="x"/>, and an element whose name holds a secret
          // word, <password>x</password> or <ns:keystorePass>x</ns:keystorePass>; attributes
          // such as Tomcat's keystorePass="x" are caught by the key=value rule above
          Pattern.compile(
              "(?i)(<property\\s+name\\s*=\\s*[\"'][^\"']*"
                  + XML_SECRET_WORDS
                  + "[^\"']*[\"']\\s+value\\s*=\\s*)(\"[^\"]*\"|'[^']*')"),
          Pattern.compile(
              "(?i)(<(?:[\\w.-]+:)?[\\w.-]*" + XML_SECRET_WORDS + "[\\w.-]*\\s*>)([^<\\r\\n]+)"),
          // GHSA-p493 group 100: user:password@ in a URL, and Oracle's thin
          // jdbc:oracle:thin:user/password@host form (default_master.properties, JDBC URLs)
          Pattern.compile("(?i)(\\b[a-z][a-z0-9+.-]*://[^/\\s:@\"'<>]+:)([^@\\s/\"'<>]+)(?=@)"),
          Pattern.compile("(?i)(\\bjdbc:oracle:[a-z]+:[^/\\s@:\"'<>]+/)([^@\\s\"'<>]+)(?=@)"));

  private static final String MASK_REPLACEMENT = Matcher.quoteReplacement(MASK);

  /** A character that makes an adjacent occurrence of a word secret part of a larger word. */
  private static final String WORD_CHAR = "[\\p{L}\\p{N}_]";

  private final Object lock = new Object();
  private final Set<String> raw = new LinkedHashSet<>();
  private volatile List<Form> forms = List.of();

  /**
   * One text to mask and the pattern, compiled at registration, that finds it: anywhere, or for a
   * word secret's raw form only where no word character touches it.
   */
  private record Form(String text, Pattern pattern) {
    static Form of(String text, boolean whole) {
      String quoted = Pattern.quote(text);
      return new Form(
          text,
          Pattern.compile(
              whole ? "(?<!" + WORD_CHAR + ")" + quoted + "(?!" + WORD_CHAR + ")" : quoted));
    }

    String apply(String in) {
      return pattern.matcher(in).replaceAll(MASK_REPLACEMENT);
    }
  }

  public Redactor() {}

  /** The process-wide instance used by the logback converter. */
  public static Redactor global() {
    return GLOBAL;
  }

  /** Registers the secret's value; false when it is too short to be masked safely. */
  public boolean register(Secret secret) {
    Objects.requireNonNull(secret, "secret");
    char[] chars = secret.chars();
    try {
      return register(new String(chars));
    } finally {
      Arrays.fill(chars, '\0');
    }
  }

  /** Registers a value; false when it is too short to be masked safely. */
  public boolean register(String value) {
    Objects.requireNonNull(value, "value");
    if (value.length() < MIN_LENGTH) {
      return false;
    }
    synchronized (lock) {
      if (!raw.add(value)) {
        return true;
      }
      // a text that is a word secret's raw form and also any other form is masked everywhere
      Map<String, Boolean> all = new LinkedHashMap<>();
      for (String v : raw) {
        boolean word = isWord(v);
        for (String f : formsOf(v)) {
          all.merge(f, word && f.equals(v), Boolean::logicalAnd);
        }
      }
      List<Form> sorted = new ArrayList<>(all.size());
      all.forEach((text, whole) -> sorted.add(Form.of(text, whole)));
      sorted.sort(
          Comparator.comparingInt((Form f) -> f.text().length())
              .reversed()
              .thenComparing(Form::text));
      forms = List.copyOf(sorted);
    }
    return true;
  }

  /** Number of registered values. */
  public int size() {
    synchronized (lock) {
      return raw.size();
    }
  }

  /** Forgets every registered value; for tests that share {@link #global()}. */
  public void clear() {
    synchronized (lock) {
      raw.clear();
      forms = List.of();
    }
  }

  /** The text with every registered form and every pattern-matched secret replaced by the mask. */
  public String redact(String text) {
    if (text == null || text.isEmpty()) {
      return text == null ? "" : text;
    }
    String out = text;
    List<Form> snapshot = forms;
    if (!snapshot.isEmpty()) {
      for (int pass = 0; pass < MAX_PASSES; pass++) {
        String before = out;
        for (Form form : snapshot) {
          out = form.apply(out);
        }
        if (out.equals(before)) {
          break;
        }
      }
    }
    for (Pattern rule : KEY_VALUE_RULES) {
      out = rule.matcher(out).replaceAll(Redactor::maskValue);
    }
    return out;
  }

  /**
   * A copy of {@code node} with every secret masked: a text value under a {@linkplain #SECRET_FIELD
   * secret field name} becomes {@link #MASK}, every other text value and every field name passes
   * {@link #redact(String)}. Masking the values of the tree, not its serialised text, means no rule
   * meets a JSON escape, and the document written from the result is always valid JSON (#369).
   */
  public JsonNode redact(JsonNode node) {
    Objects.requireNonNull(node, "node");
    if (node.isObject()) {
      ObjectNode out = JsonNodeFactory.instance.objectNode();
      for (Map.Entry<String, JsonNode> field : node.properties()) {
        JsonNode value = field.getValue();
        boolean secret =
            value.isTextual()
                && !value.asText().isEmpty()
                && SECRET_FIELD.matcher(field.getKey()).matches();
        out.set(redact(field.getKey()), secret ? TextNode.valueOf(MASK) : redact(value));
      }
      return out;
    }
    if (node.isArray()) {
      ArrayNode out = JsonNodeFactory.instance.arrayNode(node.size());
      for (JsonNode element : node) {
        out.add(redact(element));
      }
      return out;
    }
    if (node.isTextual()) {
      return TextNode.valueOf(redact(node.asText()));
    }
    return node;
  }

  /**
   * {@code value} serialised by {@code mapper} with every secret masked ({@link
   * #redact(JsonNode)}): the one way a JSON document leaves the process.
   */
  public String redactJson(ObjectMapper mapper, Object value) {
    Objects.requireNonNull(mapper, "mapper");
    try {
      return mapper.writeValueAsString(redact(mapper.<JsonNode>valueToTree(value)));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("cannot serialise a redacted document", e);
    }
  }

  /**
   * One line of text that may be a JSON document, such as a line of the JSON log: masked through
   * the tree and written compact when it parses as a JSON object, otherwise as plain text.
   */
  public String redactJsonLine(String line) {
    if (line == null || line.isEmpty()) {
      return line == null ? "" : line;
    }
    String trimmed = line.strip();
    if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
      try {
        return JSON.writeValueAsString(redact(JSON.readTree(trimmed)));
      } catch (JsonProcessingException e) {
        // not JSON after all: fall back to the text rules below
      }
    }
    return redact(line);
  }

  private static String maskValue(MatchResult m) {
    String value = m.group(2);
    String masked;
    if (value.length() >= 2 && value.charAt(0) == '"' && value.charAt(value.length() - 1) == '"') {
      masked = "\"" + MASK + "\"";
    } else if (value.length() >= 2
        && value.charAt(0) == '\''
        && value.charAt(value.length() - 1) == '\'') {
      masked = "'" + MASK + "'";
    } else {
      masked = MASK;
    }
    return Matcher.quoteReplacement(m.group(1) + masked);
  }

  /** True for a value made only of letters, which is masked as a whole word (issue #199). */
  static boolean isWord(String value) {
    return !value.isEmpty() && value.codePoints().allMatch(Character::isLetter);
  }

  private static List<String> formsOf(String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    List<String> out = new ArrayList<>(5);
    out.add(value);
    out.add(Base64.getEncoder().encodeToString(bytes));
    out.add(Base64.getEncoder().withoutPadding().encodeToString(bytes));
    out.add(URLEncoder.encode(value, StandardCharsets.UTF_8));
    // The JSON outputs (--json, the support bundle) serialise first and redact
    // the text afterwards, so a value holding a quote or a backslash appears there in its escaped
    // form (assessment item S1). Only those two characters are escaped by default for a string.
    String json = value.replace("\\", "\\\\").replace("\"", "\\\"");
    if (!json.equals(value)) {
      out.add(json);
    }
    // Config and XML files (server.xml, context.xml) hold the value with & < > " ' written as
    // entities, so a registered password containing one appears escaped there (GA review group 15).
    String xml =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;");
    if (!xml.equals(value)) {
      out.add(xml);
    }
    return out;
  }
}
