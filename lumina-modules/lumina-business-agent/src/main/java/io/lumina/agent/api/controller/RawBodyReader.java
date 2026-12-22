package io.lumina.agent.api.controller;

import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 公开回调端点共用的请求读取工具
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class RawBodyReader {

    private static final int CHUNK_BYTES = 8192;

    private static final int INITIAL_BUFFER_BYTES = 4096;

    private RawBodyReader() {
    }

    /**
     * 读取报文原始字节（验签 / 解密要求逐字节一致，不能经过字符集转换）；超过上限直接拒绝，不读入内存
     */
    public static byte[] read(HttpServletRequest request, int maxBytes) throws IOException {
        int declared = request.getContentLength();
        if (declared > maxBytes) {
            throw tooLarge();
        }
        InputStream in = request.getInputStream();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(
                declared > 0 ? Math.min(declared, maxBytes) : INITIAL_BUFFER_BYTES);
        byte[] chunk = new byte[CHUNK_BYTES];
        int total = 0;
        int read;
        while ((read = in.read(chunk)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw tooLarge();
            }
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    /** 请求头收集成小写键（平台请求头大小写不固定） */
    public static Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> headers = new HashMap<>();
        Enumeration<String> names = request.getHeaderNames();
        while (names != null && names.hasMoreElements()) {
            String name = names.nextElement();
            headers.put(name.toLowerCase(Locale.ROOT), request.getHeader(name));
        }
        return headers;
    }

    private static BusinessException tooLarge() {
        return new BusinessException(ErrorCode.BAD_REQUEST, "请求体过大");
    }
}
