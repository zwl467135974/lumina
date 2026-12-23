package io.lumina.common.util;

import java.io.Closeable;
import java.io.Flushable;
import java.io.IOException;
import java.io.Writer;
import java.util.List;

/**
 * CSV 写入器（RFC 4180）
 *
 * <p>逐行流式写出，不在内存里拼全量；文件以 UTF-8 BOM 开头，表格软件直接打开不乱码。
 * 单元格内容以公式字符（{@code = + - @}，允许前导空白）开头时前置单引号——导出内容来自用户数据，
 * 防止表格软件把某个单元格当公式执行（CSV 注入）。{@link Number} 与 {@link Boolean} 原样写出，不做这层处理。
 *
 * <p>不线程安全：一个实例只由一个线程顺序写。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class CsvWriter implements Closeable, Flushable {

    /** UTF-8 BOM */
    static final char BOM = '\uFEFF';

    /** 公式起始字符：命中时前置单引号 */
    private static final String FORMULA_PREFIXES = "=+-@";

    private final Writer out;

    public CsvWriter(Writer out) throws IOException {
        this.out = out;
        out.write(BOM);
    }

    /**
     * 写表头
     */
    public void writeHeader(String... columns) throws IOException {
        writeRow(columns);
    }

    /**
     * 写一行：null → 空单元格；Number / Boolean 原样；其余按文本转义并做公式防护
     */
    public void writeRow(Object... cells) throws IOException {
        // Arrays.asList 允许 null 元素（List.of 不允许）：null 单元格按空串写出
        writeRow(java.util.Arrays.asList(cells));
    }

    /**
     * 写一行（列表形式）
     */
    public void writeRow(List<?> cells) throws IOException {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                out.write(',');
            }
            out.write(cell(cells.get(i)));
        }
        out.write('\n');
    }

    private static String cell(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        return escape(neutralizeFormula(value.toString()));
    }

    /**
     * 单元格内容以公式字符开头时前置单引号（忽略前导空白）
     */
    static String neutralizeFormula(String value) {
        int start = 0;
        while (start < value.length() && Character.isWhitespace(value.charAt(start))) {
            start++;
        }
        if (start < value.length() && FORMULA_PREFIXES.indexOf(value.charAt(start)) >= 0) {
            return "'" + value;
        }
        return value;
    }

    /**
     * RFC 4180 转义：含双引号、逗号、换行时整体加引号，内部双引号翻倍
     */
    static String escape(String value) {
        if (value.indexOf('"') < 0 && value.indexOf(',') < 0 && value.indexOf('\n') < 0 && value.indexOf('\r') < 0) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    @Override
    public void flush() throws IOException {
        out.flush();
    }

    @Override
    public void close() throws IOException {
        out.close();
    }
}
