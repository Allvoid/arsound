package app.revanced.extension.shared.requests;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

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

/**
 * Runs {@link HttpCall} against a tiny HTTP receiver on this computer: the real request goes out and the real
 * answer comes back, only the far end is replaced.
 */
public class HttpCallTest {
    private ServerSocket server;
    private Thread thread;
    private String base;
    private final AtomicReference<String> lastMethod = new AtomicReference<>();
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<Map<String, String>> lastHeaders = new AtomicReference<>();
    private final AtomicReference<byte[]> lastBody = new AtomicReference<>();
    private volatile int answerCode = 200;
    private volatile String answerBody = "ok";
    private volatile String location = null;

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
        }, "test http receiver");
        thread.setDaemon(true);
        thread.start();
        base = "http://127.0.0.1:" + server.getLocalPort();
    }

    @After
    public void stop() throws Exception {
        server.close();
        thread.join(2000);
    }

    private void handle(Socket client) throws IOException {
        InputStream in = client.getInputStream();
        String requestLine = readLine(in);
        String[] first = requestLine.split(" ");
        lastMethod.set(first[0]);
        lastPath.set(first[1]);
        Map<String, String> headers = new LinkedHashMap<>();
        String line;
        while (!(line = readLine(in)).isEmpty()) {
            int colon = line.indexOf(':');
            headers.put(line.substring(0, colon).trim().toLowerCase(Locale.US), line.substring(colon + 1).trim());
        }
        lastHeaders.set(headers);
        int length = Integer.parseInt(headers.getOrDefault("content-length", "0"));
        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int count = in.read(body, read, length - read);
            if (count < 0) break;
            read += count;
        }
        lastBody.set(body);

        int code = answerCode;
        String text = answerBody;
        String where = location;
        if (first[1].equals("/final")) {  // the end of the redirect
            code = 200;
            text = "done";
            where = null;
        }
        byte[] answer = text.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(code).append(" Answer\r\n")
                .append("Content-Type: text/plain\r\n")
                .append("Content-Length: ").append(answer.length).append("\r\n");
        if (where != null) head.append("Location: ").append(where).append("\r\n");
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

    private HttpCall.Answer get(String path, boolean followRedirects) throws IOException {
        return HttpCall.send(base + path, "GET", null, null, 5000, 5000, followRedirects);
    }

    @Test
    public void aTwoHundredAnswerComesBackWithItsBodyAndHeadersGoOut() throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Test", "value");
        HttpCall.Answer answer = HttpCall.send(base + "/text", "GET", headers, null, 5000, 5000, true);
        assertEquals(200, answer.code);
        assertEquals("ok", answer.body);
        assertTrue(answer.ok());
        assertEquals("GET", lastMethod.get());
        assertEquals("/text", lastPath.get());
        assertEquals("value", lastHeaders.get().get("x-test"));
    }

    @Test
    public void anErrorAnswerComesBackWithItsBody() throws IOException {
        answerCode = 404;
        answerBody = "missing";
        HttpCall.Answer answer = get("/nothing", true);
        assertEquals(404, answer.code);
        assertEquals("missing", answer.body);
        assertFalse(answer.ok());
    }

    @Test
    public void aPostBodyGoesOut() throws IOException {
        byte[] body = "hello".getBytes(StandardCharsets.UTF_8);
        HttpCall.Answer answer = HttpCall.send(base + "/post", "POST", null, body, 5000, 5000, true);
        assertEquals(200, answer.code);
        assertEquals("POST", lastMethod.get());
        assertEquals("5", lastHeaders.get().get("content-length"));
        assertArrayEquals(body, lastBody.get());
    }

    @Test
    public void aRedirectIsFollowedOnlyWhenAsked() throws IOException {
        answerCode = 302;
        location = "/final";
        HttpCall.Answer kept = get("/start", false);
        assertEquals(302, kept.code);
        assertEquals("/start", lastPath.get());
        HttpCall.Answer followed = get("/start", true);
        assertEquals(200, followed.code);
        assertEquals("done", followed.body);
        assertEquals("/final", lastPath.get());
    }

    @Test
    public void anAnswerLongerThanTheLimitIsRefused() {
        // The server writes a head with the long body: the reader stops at the limit.
        answerBody = repeat((int) HttpCall.MAX_BODY_BYTES + 1);
        try {
            get("/long", true);
            fail("a body over the limit must not be read whole");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("longer than"));
        }
    }

    private static String repeat(int length) {
        char[] text = new char[length];
        java.util.Arrays.fill(text, 'x');
        return new String(text);
    }
}
