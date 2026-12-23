package io.lumina.common.util;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CsvWriter} 单元测试
 *
 * <p>固定住三件事：BOM 与逐行输出、RFC 4180 转义、公式注入防护（数字与布尔不处理）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class CsvWriterTest {

    /** 一段写入动作（允许抛 IOException） */
    interface Body {
        void writeTo(CsvWriter writer) throws IOException;
    }

    private static String write(Body body) throws IOException {
        StringWriter sink = new StringWriter();
        try (CsvWriter writer = new CsvWriter(sink)) {
            body.writeTo(writer);
        }
        return sink.toString();
    }

    @Test
    void startsWithBomAndWritesOneLinePerRow() throws IOException {
        String csv = write(w -> {
            w.writeHeader("ID", "Name");
            w.writeRow(1L, "alice");
            w.writeRow(List.of(2L, "bob"));
        });

        assertThat(csv).startsWith("\uFEFF");
        assertThat(csv.substring(1)).isEqualTo("ID,Name\n1,alice\n2,bob\n");
    }

    @Test
    void escapesQuotesCommasAndLineBreaks() throws IOException {
        String csv = write(w -> w.writeRow("a,b", "say \"hi\"", "line1\nline2", "plain", null));

        assertThat(csv.substring(1)).isEqualTo("\"a,b\",\"say \"\"hi\"\"\",\"line1\nline2\",plain,\n");
    }

    @Test
    void neutralizesFormulaLikeCells() throws IOException {
        String csv = write(w -> w.writeRow("=1+1", "+SUM(A1)", "-2+3", "@cmd", "  =HYPERLINK(\"x\")", "normal", -5L, Boolean.TRUE));

        assertThat(csv.substring(1)).isEqualTo("'=1+1,'+SUM(A1),'-2+3,'@cmd,\"'  =HYPERLINK(\"\"x\"\")\",normal,-5,true\n");
    }

    @Test
    void leavesMinusSignInsideTextAlone() throws IOException {
        assertThat(CsvWriter.neutralizeFormula("well-known")).isEqualTo("well-known");
        assertThat(CsvWriter.neutralizeFormula("")).isEqualTo("");
        assertThat(CsvWriter.neutralizeFormula("   ")).isEqualTo("   ");
    }

    @Test
    void doesNotQuoteCellsThatNeedNoQuoting() {
        assertThat(CsvWriter.escape("plain text: ok")).isEqualTo("plain text: ok");
        assertThat(CsvWriter.escape("a\r\nb")).isEqualTo("\"a\r\nb\"");
        assertThat(CsvWriter.escape("x")).isEqualTo("x");
    }
}
