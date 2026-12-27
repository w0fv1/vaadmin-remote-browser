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
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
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
                assertThat(lease.pageId()).isEqualTo(isolated);
                session.closeTab(isolated);
                await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                        assertThat(new ArrayList<>(released)).containsExactly("tab"));
                awaitTitle(session, "profile");
                assertThat(session.evaluate("localStorage.getItem('identity')").asString()).isEqualTo("profile");

                String replacement = lease.switchTabProxy(initial, "tab");
                awaitTitle(session, "tab");
                assertThat(session.state().tabs()).hasSize(1);
                assertThat(session.state().activeTabId()).isNotEqualTo(initial);
                assertThat(session.evaluate("localStorage.getItem('identity') === null").asBoolean()).isTrue();
                assertThat(lease.pageId()).isEqualTo(replacement);
                String restored = lease.switchTabProxy(replacement, null);
                awaitTitle(session, "profile");
                assertThat(session.state().tabs()).hasSize(1);
                assertThat(lease.pageId()).isEqualTo(restored);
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

    @Test
    void opensWindowThroughSelectedNodeAndPreservesWindowProfileWhenReopened() throws IOException {
        HttpServer proxy = proxy("window");
        try {
            URI endpoint = URI.create("http://127.0.0.1:" + proxy.getAddress().getPort());
            BrowserProxyProvider provider = mock(BrowserProxyProvider.class);
            BrowserProxyProvider.Lease firstProxy = mock(BrowserProxyProvider.Lease.class);
            BrowserProxyProvider.Lease secondProxy = mock(BrowserProxyProvider.Lease.class);
            when(provider.acquire("window")).thenReturn(firstProxy, secondProxy);
            when(firstProxy.endpoint()).thenReturn(endpoint);
            when(secondProxy.endpoint()).thenReturn(endpoint);
            BrowserRuntimeProperties properties = new BrowserRuntimeProperties(
                    BrowserMode.HEADLESS, BrowserChannel.CHROME, root, null);
            RemoteBrowser browser = RemoteBrowser.create(properties, provider);
            UUID windowId = UUID.randomUUID();

            try (RemoteBrowserSession lease = browser.openWindow(windowId, URL, BrowserProxyMode.SYSTEM, "window")) {
                awaitTitle(lease.session(), "window");
                assertThat(lease.profileId().value()).isEqualTo(windowId.toString());
                lease.evaluate("localStorage.setItem('window', 'persisted')");
            }
            verify(firstProxy).close();

            try (RemoteBrowserSession lease = browser.openWindow(windowId, URL, BrowserProxyMode.SYSTEM, "window")) {
                awaitTitle(lease.session(), "window");
                assertThat(lease.evaluate("localStorage.getItem('window')").asString()).isEqualTo("persisted");
            }
            verify(secondProxy).close();
        } finally {
            proxy.stop(0);
        }
    }

    @Test
    void refusesUnavailableWindowNodeAndReleasesWindowAndProxyLeases() {
        BrowserProxyProvider provider = mock(BrowserProxyProvider.class);
        BrowserProxyProvider.Lease invalid = mock(BrowserProxyProvider.Lease.class);
        when(provider.acquire("missing")).thenThrow(new IllegalStateException("节点不存在"));
        when(provider.acquire("invalid")).thenReturn(invalid);
        when(invalid.endpoint()).thenReturn(URI.create("https://127.0.0.1:8080"));
        BrowserRuntimeProperties properties = new BrowserRuntimeProperties(
                BrowserMode.HEADLESS, BrowserChannel.CHROME, root, null);
        RemoteBrowser browser = RemoteBrowser.create(properties, provider);
        UUID windowId = UUID.randomUUID();

        assertThatThrownBy(() -> browser.openWindow(windowId, "about:blank", BrowserProxyMode.SYSTEM, "missing"))
                .isInstanceOf(IllegalStateException.class).hasRootCauseMessage("节点不存在");
        assertThatThrownBy(() -> browser.openWindow(windowId, "about:blank", BrowserProxyMode.SYSTEM, "absent-lease"))
                .isInstanceOf(IllegalStateException.class).hasRootCauseMessage("代理节点未返回连接");
        assertThatThrownBy(() -> browser.openWindow(windowId, "about:blank", BrowserProxyMode.SYSTEM, "invalid"))
                .isInstanceOf(IllegalStateException.class).hasRootCauseMessage("代理端点需要 HTTP 或 SOCKS5 地址和端口");
        verify(invalid).close();
        assertThatThrownBy(() -> browser.openWindow(windowId, "about:blank", BrowserProxyMode.DIRECT, "invalid"))
                .isInstanceOf(IllegalArgumentException.class);

        try (RemoteBrowserSession lease = browser.openWindow(windowId, "about:blank", BrowserProxyMode.DIRECT)) {
            assertThat(lease.isAvailable()).isTrue();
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
