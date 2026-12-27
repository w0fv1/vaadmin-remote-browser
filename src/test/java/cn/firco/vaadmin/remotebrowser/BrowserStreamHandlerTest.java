package cn.firco.vaadmin.remotebrowser;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BrowserStreamHandlerTest {
    @Test
    void viewerCanOpenTabsButCannotReadOrOverrideProxySettings() {
        BrowserSessionManager manager = mock(BrowserSessionManager.class);
        BrowserSession session = mock(BrowserSession.class);
        when(manager.require("session")).thenReturn(session);
        BrowserStreamHandler handler = new BrowserStreamHandler(manager, new ObjectMapper());
        WebSocketSession socket = socket(new AtomicBoolean(true));

        handler.handleTextMessage(socket, new TextMessage("{\"type\":\"tab.proxy.nodes\"}"));
        handler.handleTextMessage(socket, new TextMessage("{\"type\":\"tab.proxy\",\"proxyNodeId\":\"other\"}"));
        handler.handleTextMessage(socket, new TextMessage("{\"type\":\"tab.open\",\"proxyNodeId\":\"other\"}"));

        verify(manager, never()).proxyProvider();
        verify(session).openTab("about:blank");
        verifyNoMoreInteractions(session);
    }

    @Test
    void tracksMultipleViewersAcrossDisconnectionsAndReconnects() {
        ObjectMapper mapper = new ObjectMapper();
        BrowserSessionManager manager = mock(BrowserSessionManager.class);
        BrowserProfileLease lease = new BrowserProfileLease(
                TestProfileRoot.create("viewer-count"), BrowserEnvironmentProfile.nativeProfile(BrowserProfileId.DEFAULT), () -> {});
        BrowserSession session = new BrowserSession("session", mock(ChromeBrowser.class), mapper,
                BrowserMode.HEADLESS, BrowserChannel.CHROME, BrowserMediaPolicy.MUTE, lease, null);
        when(manager.require("session")).thenReturn(session);
        BrowserStreamHandler handler = new BrowserStreamHandler(manager, mapper);
        AtomicBoolean firstOpen = new AtomicBoolean(true);
        AtomicBoolean secondOpen = new AtomicBoolean(true);
        AtomicBoolean thirdOpen = new AtomicBoolean(true);
        WebSocketSession first = socket(firstOpen);
        WebSocketSession second = socket(secondOpen);
        WebSocketSession third = socket(thirdOpen);
        try (RemoteBrowserSession handle = new RemoteBrowserSession(session, session::close)) {
            assertThat(handle.hasViewers()).isFalse();
            handler.afterConnectionEstablished(first);
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                verify(first, atLeastOnce()).sendMessage(any());
                assertThat(handle.hasViewers()).isTrue();
            });
            handler.afterConnectionEstablished(second);
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> verify(second, atLeastOnce()).sendMessage(any()));

            firstOpen.set(false);
            await().during(Duration.ofMillis(200)).atMost(Duration.ofSeconds(2)).until(handle::hasViewers);
            secondOpen.set(false);
            await().atMost(Duration.ofSeconds(5)).until(() -> !handle.hasViewers());

            handler.afterConnectionEstablished(third);
            await().atMost(Duration.ofSeconds(5)).until(handle::hasViewers);
            thirdOpen.set(false);
            await().atMost(Duration.ofSeconds(5)).until(() -> !handle.hasViewers());
        } finally {
            firstOpen.set(false);
            secondOpen.set(false);
            thirdOpen.set(false);
        }
    }

    private WebSocketSession socket(AtomicBoolean open) {
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.getUri()).thenReturn(URI.create("ws://localhost/browser-stream/session"));
        when(socket.isOpen()).thenAnswer(invocation -> open.get());
        return socket;
    }
}
