package io.jaiclaw.gateway.mcp.transport;

import io.jaiclaw.core.http.ProxyAwareHttpClientFactory;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.Executors;

/**
 * {@link SseHttpTransport} implementation backed by {@code java.net.http.HttpClient}.
 * Uses a dedicated cached thread pool executor to avoid ForkJoinPool deadlocks
 * when the SSE stream reader and HttpClient.send() compete for common pool threads.
 */
public class JavaHttpSseTransport implements SseHttpTransport {

    private final HttpClient httpClient;
    private final String authToken;

    public JavaHttpSseTransport(String serverName) {
        this(serverName, null);
    }

    /**
     * @param serverName used to name the transport's threads
     * @param authToken  sent as {@code Authorization: Bearer <token>} on the SSE GET and
     *                   every POST; null/blank = no header
     */
    public JavaHttpSseTransport(String serverName, String authToken) {
        this.authToken = authToken;
        this.httpClient = ProxyAwareHttpClientFactory.newBuilder()
                .executor(Executors.newCachedThreadPool(r -> {
                    Thread t = new Thread(r, "mcp-http-" + serverName);
                    t.setDaemon(true);
                    return t;
                }))
                .build();
    }

    @Override
    public InputStream connectSseStream(String url) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Accept", "text/event-stream")
                .GET();
        HttpRequest request = withAuth(builder).build();

        HttpResponse<InputStream> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofInputStream());

        return response.body();
    }

    @Override
    public int postJsonRpc(String url, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        HttpRequest request = withAuth(builder).build();

        HttpResponse<String> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofString());

        return response.statusCode();
    }

    private HttpRequest.Builder withAuth(HttpRequest.Builder builder) {
        if (authToken != null && !authToken.isBlank()) {
            builder.header("Authorization", "Bearer " + authToken);
        }
        return builder;
    }
}
