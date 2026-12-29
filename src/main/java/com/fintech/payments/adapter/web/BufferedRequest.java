package com.fintech.payments.adapter.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** A request whose body was read into memory, up to a limit, and can be read again. */
public final class BufferedRequest extends HttpServletRequestWrapper {
    /** Far more than any message of ours or a provider's needs. */
    public static final int LONGEST = 64 * 1024;

    private final byte[] body;
    private final boolean tooLong;

    private BufferedRequest(HttpServletRequest request, byte[] body, boolean tooLong) {
        super(request);
        this.body = body;
        this.tooLong = tooLong;
    }

    public static BufferedRequest of(HttpServletRequest request) throws IOException {
        var input = request.getInputStream();
        var body = input.readNBytes(LONGEST);
        return new BufferedRequest(request, body, input.read() >= 0);
    }

    /** Whether there is more than the part that was kept. */
    public boolean tooLong() {
        return tooLong;
    }

    public String text() {
        return new String(body, StandardCharsets.UTF_8);
    }

    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
    }

    @Override
    public ServletInputStream getInputStream() {
        var copy = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public int read() {
                return copy.read();
            }

            @Override
            public int read(byte[] into, int offset, int length) {
                return copy.read(into, offset, length);
            }

            @Override
            public boolean isFinished() {
                return copy.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException("requests are read synchronously");
            }
        };
    }
}
