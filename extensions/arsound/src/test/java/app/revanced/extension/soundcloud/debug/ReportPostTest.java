package app.revanced.extension.soundcloud.debug;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Runs {@link ReportPost} against a tiny HTTP receiver on this computer: the real request goes out and the real
 * answer comes back, only the server of the developer is replaced.
 */
public class ReportPostTest {
    private ServerSocket server;
    private Thread thread;
    private String url;
    private final AtomicReference<byte[]> received = new AtomicReference<>();
    private final AtomicReference<Map<String, String>> receivedHeaders = new AtomicReference<>();
    private volatile int answerCode = 201;
    private volatile String answerBody = "{\"id\":\"1\"}";

    @Before
    public void start() throws Exception {
        server = new ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"));
        thread = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket client = server.accept()) {
                    handle(client);
                } catch (IOException ex) {
                    // The server is closed at the end of the test.
                }
            }
        }, "test report receiver");
        thread.setDaemon(true);
        thread.start();
        url = "http://127.0.0.1:" + server.getLocalPort() + "/api/reports";
    }

    @After
    public void stop() throws Exception {
        server.close();
        thread.join(2000);
    }

    private void handle(Socket client) throws IOException {
        InputStream in = client.getInputStream();
        String requestLine = readLine(in);
        assertTrue(requestLine.startsWith("POST /api/reports "));
        Map<String, String> headers = new LinkedHashMap<>();
        String line;
        while (!(line = readLine(in)).isEmpty()) {
            int colon = line.indexOf(':');
            headers.put(line.substring(0, colon).trim().toLowerCase(Locale.US), line.substring(colon + 1).trim());
        }
        int length = Integer.parseInt(headers.getOrDefault("content-length", "0"));
        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int count = in.read(body, read, length - read);
            if (count < 0) break;
            read += count;
        }
        received.set(body);
        receivedHeaders.set(headers);

        byte[] answer = answerBody.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(answerCode).append(" Answer\r\n")
                .append("Content-Type: application/json\r\n")
                .append("Content-Length: ").append(answer.length).append("\r\n");
        if (answerCode == 429) head.append("Retry-After: 120\r\n");
        head.append("Connection: close\r\n\r\n");
        OutputStream out = client.getOutputStream();
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(answer);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int value;
        while ((value = in.read()) >= 0) {
            if (value == '\n') break;
            if (value != '\r') line.write(value);
        }
        return new String(line.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] gzip(byte[] text) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(text);
        }
        return out.toByteArray();
    }

    private static byte[] gunzip(byte[] body) throws Exception {
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(body))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = gzip.read(buffer)) > 0) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    @Test
    public void aReportGoesAsPostWithHeadersAndGzipText() throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-App", "arsound-android");
        headers.put("X-Kind", "crash");
        headers.put("X-Comment", "hello+world");
        byte[] text = "the report\n".getBytes(StandardCharsets.UTF_8);

        ReportPost.Answer answer = ReportPost.send(url, headers, gzip(text), 5000, 5000);

        assertEquals(201, answer.code);
        assertEquals("{\"id\":\"1\"}", answer.body);
        assertEquals("arsound-android", receivedHeaders.get().get("x-app"));
        assertEquals("crash", receivedHeaders.get().get("x-kind"));
        assertEquals("hello+world", receivedHeaders.get().get("x-comment"));
        assertArrayEquals(text, gunzip(received.get()));
    }

    @Test
    public void theWaitOf429IsReadFromTheServer() throws Exception {
        answerCode = 429;
        answerBody = "{\"error\":\"too many reports\"}";
        ReportPost.Answer answer = ReportPost.send(url, new LinkedHashMap<>(), gzip(new byte[0]), 5000, 5000);
        assertEquals(429, answer.code);
        assertEquals(120_000, answer.retryAfterMs);
        assertTrue(answer.body.contains("too many"));
    }

    @Test
    public void anErrorAnswerIsReadToo() throws Exception {
        answerCode = 403;
        answerBody = "{\"error\":\"bad app key\"}";
        ReportPost.Answer answer = ReportPost.send(url, new LinkedHashMap<>(), gzip(new byte[0]), 5000, 5000);
        assertEquals(403, answer.code);
        assertTrue(answer.body.contains("bad app key"));
        assertEquals(0, answer.retryAfterMs);
    }
}
