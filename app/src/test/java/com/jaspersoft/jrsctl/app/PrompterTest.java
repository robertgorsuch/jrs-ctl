package com.jaspersoft.jrsctl.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.jline.reader.CompletingParsedLine;
import org.jline.reader.ParsedLine;
import org.jline.reader.Parser.ParseContext;
import org.junit.jupiter.api.Test;

class PrompterTest {

  /**
   * JLine logs "does not support the CompletingParsedLine interface" on every path prompt unless
   * the parser's lines implement it; the whole line is one path, so nothing is quoted or escaped.
   */
  @Test
  void should_parse_the_whole_line_as_one_unescaped_path_when_completing() {
    String typed = "C:\\Program Files\\hot fix.zip";

    ParsedLine parsed = Prompter.WHOLE_LINE_PARSER.parse(typed, 11, ParseContext.COMPLETE);

    assertThat(parsed).isInstanceOf(CompletingParsedLine.class);
    CompletingParsedLine line = (CompletingParsedLine) parsed;
    assertThat(line.word()).isEqualTo(typed);
    assertThat(line.rawWordCursor()).isEqualTo(11);
    assertThat(line.rawWordLength()).isEqualTo(typed.length());
    assertThat(line.escape(typed, true)).hasToString(typed);
  }

  /**
   * Field test 3: without a JLine terminal an edited value is shown in brackets; Enter keeps it.
   */
  @Test
  void should_keep_the_shown_value_when_enter_is_the_answer_to_an_edit() {
    java.io.StringWriter text = new java.io.StringWriter();
    java.io.PrintWriter out = new java.io.PrintWriter(text, true);
    try {
      Prompter.override(new java.io.StringReader("\nnew\n"));

      assertThat(Prompter.edit(out, "key: ", "old", java.util.List.of())).contains("old");
      assertThat(Prompter.edit(out, "key: ", "old", java.util.List.of())).contains("new");
      assertThat(Prompter.edit(out, "key: ", "old", java.util.List.of())).isEmpty();
      assertThat(text.toString()).contains("key: [old]");
    } finally {
      Prompter.reset();
    }
  }

  /**
   * GHSA-p493 group 231: without a console the operator is warned that the answer will show, and
   * the answer is read as characters, line by line, with no String made of it.
   */
  @Test
  void should_warn_and_read_a_secret_as_chars_when_there_is_no_console() throws Exception {
    java.io.StringWriter text = new java.io.StringWriter();
    java.io.PrintWriter out = new java.io.PrintWriter(text, true);
    try {
      Prompter.override(new java.io.StringReader("s3cret\r\nnext\n"));

      assertThat(Prompter.secret(out, "Password: "))
          .hasValueSatisfying(c -> assertThat(new String(c)).isEqualTo("s3cret"));
      assertThat(Prompter.secret(out, "Again: "))
          .hasValueSatisfying(c -> assertThat(new String(c)).isEqualTo("next"));
      assertThat(Prompter.secret(out, "More: ")).isEmpty();
      assertThat(text.toString()).contains("what you type will be shown");
    } finally {
      Prompter.reset();
    }
  }
}
