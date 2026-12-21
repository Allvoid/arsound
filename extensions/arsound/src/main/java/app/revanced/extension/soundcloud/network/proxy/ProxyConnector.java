package app.revanced.extension.soundcloud.network.proxy;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Opens a TCP connection to a target through a manual proxy, doing the proxy protocol here rather than relying on
 * what {@code java.net.Proxy} or OkHttp support: HTTP CONNECT, CONNECT inside TLS (an HTTPS proxy), SOCKS4a and
 * SOCKS5, the last two with their username/password authentication.
 * <p>
 * The caller gets a socket already connected to the target; TLS to the target, if any, is layered on top by the
 * caller, so the certificate is still checked for the target's name end to end. Used by {@link LocalProxyRelay} for
 * every connection of the app, by {@link ProxyTester} and by the network diagnostics. Everything is plain Java and
 * tested on the JVM against small local proxy servers.
 */
public final class ProxyConnector {
    /** Thrown when the proxy refused or broke the negotiation; the message never contains the password. */
    public static class ProxyException extends IOException {
        public ProxyException(String message) {
            super(message);
        }
    }

    /** The proxy asked for credentials and did not accept the ones given (HTTP 407, SOCKS5 status not zero). */
    public static final class ProxyAuthException extends ProxyException {
        public ProxyAuthException(String message) {
            super(message);
        }
    }

    private static final int MAX_HEADER_LINE = 8 * 1024;
    private static final int MAX_HEADERS = 64 * 1024;

    private ProxyConnector() {
    }

    /**
     * Connects to {@code targetHost:targetPort} through {@code config}. The returned socket is ready for the
     * application protocol (for example a TLS handshake with the target), has no read timeout and must be closed
     * by the caller.
     */
    public static Socket openTunnel(ProxyConfig config, String targetHost, int targetPort, int timeoutMs) throws IOException {
        if (config == null) throw new ProxyException("No proxy configured");
        String problem = config.error();
        if (problem != null) throw new ProxyException("Invalid proxy configuration (" + problem + ")");
        String host = cleanTargetHost(targetHost);
        if (host == null || host.isEmpty()) throw new ProxyException("Invalid target host");
        if (targetPort < 1 || targetPort > 65535) throw new ProxyException("Invalid target port");
        int timeout = timeoutMs > 0 ? timeoutMs : 15_000;

        Socket socket = null;
        try {
            switch (config.type) {
                case HTTP:
                    socket = openRawProxySocket(config, timeout);
                    httpConnect(socket, config, host, targetPort);
                    break;
                case HTTPS:
                    socket = openRawProxySocket(config, timeout);
                    socket = tlsToProxy(socket, config, timeout);
                    httpConnect(socket, config, host, targetPort);
                    break;
                case SOCKS4:
                    socket = openRawProxySocket(config, timeout);
                    socks4Tunnel(socket, config, host, targetPort);
                    break;
                case SOCKS5:
                    socket = openRawProxySocket(config, timeout);
                    socks5Tunnel(socket, config, host, targetPort);
                    break;
                default:
                    throw new ProxyException("Unsupported proxy type " + config.type);
            }
            socket.setSoTimeout(0);
            Socket ready = socket;
            socket = null;
            return ready;
        } finally {
            if (socket != null) closeQuietly(socket);
        }
    }

    /**
     * Connects to the proxy itself: a plain TCP socket for HTTP and SOCKS, or a TLS socket already verified for the
     * proxy's host name for HTTPS. Package-private: the relay needs it for plain HTTP requests, which an HTTP proxy
     * receives in absolute form rather than as a CONNECT tunnel.
     */
    static Socket openProxyConnection(ProxyConfig config, int timeoutMs) throws IOException {
        int timeout = timeoutMs > 0 ? timeoutMs : 15_000;
        Socket raw = openRawProxySocket(config, timeout);
        if (config.type == ProxyType.HTTPS) {
            try {
                return tlsToProxy(raw, config, timeout);
            } catch (IOException | RuntimeException ex) {
                closeQuietly(raw);
                throw ex;
            }
        }
        return raw;
    }

    private static Socket openRawProxySocket(ProxyConfig config, int timeoutMs) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(asciiHost(config.host), config.port), timeoutMs);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(timeoutMs);
            return socket;
        } catch (IOException | RuntimeException ex) {
            closeQuietly(socket);
            throw ex;
        }
    }

    private static SSLSocket tlsToProxy(Socket raw, ProxyConfig config, int timeoutMs) throws IOException {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket tls = (SSLSocket) factory.createSocket(raw, config.host, config.port, true);
        try {
            tls.setSoTimeout(timeoutMs);
            // The TLS handshake itself must check that the certificate is for the proxy's host name (or IP).
            javax.net.ssl.SSLParameters parameters = tls.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            tls.setSSLParameters(parameters);
            tls.startHandshake();
            return tls;
        } catch (IOException | RuntimeException ex) {
            closeQuietly(tls);
            throw ex;
        }
    }

    private static void httpConnect(Socket socket, ProxyConfig config, String host, int port) throws IOException {
        String authority = ProxyConfig.authority(host, port);
        StringBuilder request = new StringBuilder();
        request.append("CONNECT ").append(authority).append(" HTTP/1.1\r\n");
        request.append("Host: ").append(authority).append("\r\n");
        request.append("Proxy-Connection: Keep-Alive\r\n");
        request.append("User-Agent: Arsound\r\n");
        appendProxyAuthorization(request, config);
        request.append("\r\n");
        OutputStream out = socket.getOutputStream();
        out.write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.flush();

        InputStream in = socket.getInputStream();
        String status = readLine(in, MAX_HEADER_LINE);
        if (status == null) throw new ProxyException("The proxy closed the connection without an answer");
        int code = statusCode(status);
        int total = status.length();
        for (int i = 0; i < 256; i++) {
            String line = readLine(in, MAX_HEADER_LINE);
            if (line == null) throw new ProxyException("The proxy closed the connection while answering CONNECT");
            if (line.isEmpty()) break;
            total += line.length();
            if (total > MAX_HEADERS) throw new ProxyException("The proxy sent too many headers");
        }
        if (code == 407) throw new ProxyAuthException("The proxy rejected the login or password (HTTP 407)");
        if (code < 200 || code >= 300) throw new ProxyException("The proxy refused CONNECT: " + status.trim());
    }

    /** The status code of an HTTP status line, or -1 when it is not one. */
    private static int statusCode(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 2 || !parts[0].toUpperCase(Locale.ROOT).startsWith("HTTP/")) return -1;
        if (parts[1].length() != 3) return -1;
        for (int i = 0; i < 3; i++) if (!Character.isDigit(parts[1].charAt(i))) return -1;
        return Integer.parseInt(parts[1]);
    }

    /** Adds the Basic proxy authorization line to a request being built, if the proxy has a login. */
    static void appendProxyAuthorization(StringBuilder request, ProxyConfig config) {
        if (!config.hasCredentials()) return;
        String pair = config.username + ":" + config.password;
        String encoded = Base64Encoder.encode(pair.getBytes(StandardCharsets.UTF_8));
        request.append("Proxy-Authorization: Basic ").append(encoded).append("\r\n");
    }

    // region SOCKS4 / SOCKS4a

    private static void socks4Tunnel(Socket socket, ProxyConfig config, String host, int port) throws IOException {
        byte[] ipv4 = ipv4(host);
        byte[] domain;
        if (ipv4 != null) {
            domain = null;
        } else {
            if (host.indexOf(':') >= 0) throw new ProxyException("SOCKS4 does not support an IPv6 target");
            // SOCKS4a: a made-up address 0.0.0.1, then the name after the user id, resolved by the proxy.
            ipv4 = new byte[]{0, 0, 0, 1};
            domain = asciiHost(host).getBytes(StandardCharsets.US_ASCII);
            if (domain.length > 255) throw new ProxyException("Host name is too long for SOCKS4");
        }
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        packet.write(4);
        packet.write(1);
        packet.write((port >>> 8) & 0xFF);
        packet.write(port & 0xFF);
        packet.write(ipv4, 0, 4);
        byte[] user = config.username.getBytes(StandardCharsets.UTF_8);
        packet.write(user, 0, user.length);
        packet.write(0);
        if (domain != null) {
            packet.write(domain, 0, domain.length);
            packet.write(0);
        }
        OutputStream out = socket.getOutputStream();
        out.write(packet.toByteArray());
        out.flush();

        DataInputStream in = new DataInputStream(socket.getInputStream());
        int version = in.read();
        int status = in.read();
        if (version < 0 || status < 0) throw new ProxyException("The SOCKS4 proxy closed the connection");
        byte[] rest = new byte[6];
        in.readFully(rest);
        if (status == 90) return;
        if (status == 92) throw new ProxyException("SOCKS4 proxy requires identd (reply 92)");
        if (status == 93) throw new ProxyAuthException("The SOCKS4 proxy rejected the user id (reply 93)");
        throw new ProxyException("SOCKS4 proxy refused the connection (reply " + status + ")");
    }

    // endregion

    // region SOCKS5

    private static void socks5Tunnel(Socket socket, ProxyConfig config, String host, int port) throws IOException {
        OutputStream out = socket.getOutputStream();
        DataInputStream in = new DataInputStream(socket.getInputStream());
        boolean credentials = config.hasCredentials();
        if (credentials) {
            // Offer both: a SOCKS5 server that needs no login may pick no-auth even if the user filled one in.
            out.write(new byte[]{5, 2, 0, 2});
        } else {
            out.write(new byte[]{5, 1, 0});
        }
        out.flush();
        int version = in.readUnsignedByte();
        if (version != 5) throw new ProxyException("The SOCKS5 proxy answered with version " + version);
        int method = in.readUnsignedByte();
        if (method == 0xFF) {
            throw new ProxyAuthException(credentials
                    ? "The SOCKS5 proxy accepted none of the offered authentication methods"
                    : "The SOCKS5 proxy requires a login and password");
        }
        if (method == 2) {
            if (!credentials) throw new ProxyAuthException("The SOCKS5 proxy requires a login and password");
            socks5Authenticate(out, in, config);
        } else if (method != 0) {
            throw new ProxyException("The SOCKS5 proxy chose unsupported authentication method " + method);
        }

        byte[] address;
        int addressType;
        byte[] ipv4 = ipv4(host);
        if (ipv4 != null) {
            addressType = 1;
            address = ipv4;
        } else if (host.indexOf(':') >= 0) {
            addressType = 4;
            address = ipv6(host);
        } else {
            addressType = 3;
            address = asciiHost(host).getBytes(StandardCharsets.US_ASCII);
            if (address.length == 0 || address.length > 255) throw new ProxyException("Host name is too long for SOCKS5");
        }
        ByteArrayOutputStream request = new ByteArrayOutputStream();
        request.write(5);
        request.write(1);
        request.write(0);
        request.write(addressType);
        if (addressType == 3) request.write(address.length);
        request.write(address, 0, address.length);
        request.write((port >>> 8) & 0xFF);
        request.write(port & 0xFF);
        out.write(request.toByteArray());
        out.flush();

        int replyVersion = in.readUnsignedByte();
        int reply = in.readUnsignedByte();
        if (replyVersion != 5) throw new ProxyException("The SOCKS5 proxy answered with version " + replyVersion);
        in.readUnsignedByte();
        int boundType = in.readUnsignedByte();
        if (boundType == 1) {
            in.readFully(new byte[4]);
        } else if (boundType == 4) {
            in.readFully(new byte[16]);
        } else if (boundType == 3) {
            int length = in.readUnsignedByte();
            in.readFully(new byte[length]);
        } else {
            throw new ProxyException("The SOCKS5 proxy sent an unknown address type " + boundType);
        }
        in.readUnsignedShort();
        if (reply == 0) return;
        throw new ProxyException("SOCKS5 proxy refused the connection: " + socks5Reply(reply));
    }

    private static void socks5Authenticate(OutputStream out, DataInputStream in, ProxyConfig config) throws IOException {
        byte[] user = config.username.getBytes(StandardCharsets.UTF_8);
        byte[] password = config.password.getBytes(StandardCharsets.UTF_8);
        if (user.length == 0 || user.length > 255 || password.length > 255) {
            throw new ProxyAuthException("SOCKS5 login and password must be 1 to 255 bytes");
        }
        ByteArrayOutputStream auth = new ByteArrayOutputStream();
        auth.write(1);
        auth.write(user.length);
        auth.write(user, 0, user.length);
        auth.write(password.length);
        auth.write(password, 0, password.length);
        out.write(auth.toByteArray());
        out.flush();
        int version = in.readUnsignedByte();
        int status = in.readUnsignedByte();
        if (version != 1) throw new ProxyException("The SOCKS5 proxy answered authentication with version " + version);
        if (status != 0) throw new ProxyAuthException("The SOCKS5 proxy rejected the login or password (status " + status + ")");
    }

    private static String socks5Reply(int reply) {
        switch (reply) {
            case 1:
                return "general failure (1)";
            case 2:
                return "connection not allowed by ruleset (2)";
            case 3:
                return "network unreachable (3)";
            case 4:
                return "host unreachable (4)";
            case 5:
                return "connection refused (5)";
            case 6:
                return "TTL expired (6)";
            case 7:
                return "command not supported (7)";
            case 8:
                return "address type not supported (8)";
            default:
                return "reply " + reply;
        }
    }

    // endregion

    // region Addresses and small helpers

    private static String cleanTargetHost(String host) {
        if (host == null) return null;
        String clean = host.trim();
        if (clean.startsWith("[") && clean.endsWith("]")) clean = clean.substring(1, clean.length() - 1);
        if (clean.isEmpty()) return null;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            if (c <= ' ' || c == '/' || c == '\\' || c == '@' || c == '?' || c == '#') return null;
        }
        return clean;
    }

    /** A host name in ASCII (punycode), as the proxy protocols carry it. */
    private static String asciiHost(String host) {
        for (int i = 0; i < host.length(); i++) {
            if (host.charAt(i) > 0x7F) return java.net.IDN.toASCII(host);
        }
        return host;
    }

    /** The four bytes of an IPv4 literal, or null when the text is not one. Never asks a resolver. */
    static byte[] ipv4(String host) {
        if (host == null) return null;
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return null;
        byte[] address = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) return null;
            int value = 0;
            for (int j = 0; j < part.length(); j++) {
                char c = part.charAt(j);
                if (c < '0' || c > '9') return null;
                value = value * 10 + (c - '0');
            }
            if (value > 255) return null;
            address[i] = (byte) value;
        }
        return address;
    }

    private static byte[] ipv6(String host) throws ProxyException {
        try {
            InetAddress address = InetAddress.getByName(host);
            if (address instanceof Inet6Address) return address.getAddress();
        } catch (IOException | RuntimeException ignored) {
            // Reported below as an invalid literal.
        }
        throw new ProxyException("Invalid IPv6 address: " + host);
    }

    /** One CRLF- or LF-terminated line, read byte by byte so nothing after it is consumed. Null at end of stream. */
    static String readLine(InputStream in, int maxLength) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                byte[] bytes = line.toByteArray();
                int length = bytes.length;
                if (length > 0 && bytes[length - 1] == '\r') length--;
                return new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
            }
            if (line.size() >= maxLength) throw new IOException("Line is too long");
            line.write(b);
        }
        if (line.size() == 0) return null;
        return new String(line.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException | RuntimeException ignored) {
            // Nothing more can be done with a socket that fails to close.
        }
    }

    // endregion
}
