package cn.firco.vaadmin.remotebrowser;

import com.sun.net.httpserver.HttpServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

final class BrowserProxySessionTest {
    private static final String URL = "http://proxy-fixture.invalid/";
    @TempDir Path root;

    @Test
    void routesProfileAndIsolatedTabSeparatelyAndReleasesBoth() throws IOException {
        HttpServer profileProxy = proxy("profile");
        HttpServer tabProxy = proxy("tab");
        try {
            List<String> released = new CopyOnWriteArrayList<>();
            BrowserProxyProvider provider = new BrowserProxyProvider() {
                private @Nullable String selected;

                @Override public List<Node> nodes() {
                    return List.of(new Node("profile", "Profile proxy"), new Node("tab", "Tab proxy"));
                }

                @Override public @Nullable String defaultNode(BrowserProfileId id) {
                    return selected;
                }

                @Override public void saveDefaultNode(BrowserProfileId id, @Nullable String node) {
                    selected = node;
                }

                @Override public Lease acquire(String id) {
                    int port = (id.equals("profile") ? profileProxy : tabProxy).getAddress().getPort();
                    return new Lease() {
                        @Override public URI endpoint() { return URI.create("http://127.0.0.1:" + port); }
                        @Override public void close() { released.add(id); }
                    };
                }
            };
            ObjectMapper mapper = new ObjectMapper();
            BrowserRuntimeProperties properties = new BrowserRuntimeProperties(BrowserMode.HEADLESS, BrowserChannel.CHROME, root, null);
            BrowserSessionManager manager = new BrowserSessionManager(new BrowserRuntime(properties, mapper), properties,
                    new BrowserEnvironmentStore(properties, mapper), mapper, provider);
            provider.saveDefaultNode(BrowserProfileId.DEFAULT, "profile");
            try (RemoteBrowserSession lease = manager.open(BrowserProfileId.DEFAULT, URL)) {
                BrowserSession session = lease.session();
                awaitTitle(session, "profile");
                session.evaluate("localStorage.setItem('identity', 'profile')");
                String initial = session.state().activeTabId();

                lease.openTabWithProxyNode(URL, "tab");
                awaitTitle(session, "tab");
                assertThat(session.evaluate("localStorage.getItem('identity') === null").asBoolean()).isTrue();
                String isolated = session.state().activeTabId();
                assertThat(isolated).isNotEqualTo(initial);
                assertThat(session.state().tabs()).anyMatch(tab -> tab.id().equals(isolated) && "tab".equals(tab.proxyNodeId()));
                session.closeTab(isolated);
                await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                        assertThat(new ArrayList<>(released)).containsExactly("tab"));
                awaitTitle(session, "profile");
                assertThat(session.evaluate("localStorage.getItem('identity')").asString()).isEqualTo("profile");

                session.switchTabProxy(initial, "tab");
                awaitTitle(session, "tab");
                assertThat(session.state().tabs()).hasSize(1);
                assertThat(session.state().activeTabId()).isNotEqualTo(initial);
                assertThat(session.evaluate("localStorage.getItem('identity') === null").asBoolean()).isTrue();
                session.switchTabProxy(session.state().activeTabId(), null);
                awaitTitle(session, "profile");
                assertThat(session.state().tabs()).hasSize(1);
                assertThat(session.evaluate("localStorage.getItem('identity')").asString()).isEqualTo("profile");
            } finally {
                manager.shutdown();
            }
            assertThat(released).containsExactly("tab", "tab", "profile");
        } finally {
            tabProxy.stop(0);
            profileProxy.stop(0);
        }
    }

    @Test
    void acceptsExplicitEndpointsWithoutSpringOrProxyProvider() throws IOException {
        HttpServer proxy = proxy("explicit");
        try {
            URI endpoint = URI.create("http://127.0.0.1:" + proxy.getAddress().getPort());
            BrowserRuntimeProperties properties = new BrowserRuntimeProperties(BrowserMode.HEADLESS, BrowserChannel.CHROME, root, null);
            RemoteBrowser browser = RemoteBrowser.create(properties);
            try (RemoteBrowserSession lease = browser.openPrivate(BrowserProfileId.DEFAULT, URL, endpoint)) {
                awaitTitle(lease.session(), "explicit");
                String page = lease.openTab(URL, endpoint);
                awaitTitle(lease.session(), "explicit");
                assertThat(lease.pageId()).isEqualTo(page);
                assertThat(lease.session().state().tabs()).hasSize(2);
            }
        } finally {
            proxy.stop(0);
        }
    }

    private static HttpServer proxy(String title) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] html = ("<title>" + title + "</title>").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html");
                exchange.sendResponseHeaders(200, html.length);
                exchange.getResponseBody().write(html);
            }
        });
        server.start();
        return server;
    }

    private static void awaitTitle(BrowserSession session, String title) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            session.capture();
            assertThat(session.browserInfo().activeTitle()).isEqualTo(title);
        });
    }
}
