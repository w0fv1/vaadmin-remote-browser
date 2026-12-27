package cn.firco.vaadmin.remotebrowser;

import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RemoteBrowserSession implements AutoCloseable {
    private final BrowserSession session;
    private final Runnable release;
    private final AtomicBoolean closed = new AtomicBoolean();

    RemoteBrowserSession(BrowserSession session, Runnable release) {
        this.session = session;
        this.release = release;
    }

    public String pageId() { return session.state().activeTabId(); }

    public String sessionId() {
        return session.id();
    }

    public boolean hasViewers() {
        return !closed.get() && session.hasViewers();
    }

    public boolean isAvailable() {
        return !closed.get() && session.isAvailable();
    }

    public void navigate(String url) {
        if (closed.get()) throw new IllegalStateException("浏览器会话已关闭");
        session.navigate(java.util.Objects.requireNonNull(url));
    }

    public String openTab(String url, URI proxyEndpoint) {
        if (closed.get()) throw new IllegalStateException("浏览器会话已关闭");
        return session.openTab(url, Objects.requireNonNull(proxyEndpoint));
    }

    public String openTabWithProxyNode(String url, String nodeId) {
        if (closed.get()) throw new IllegalStateException("浏览器会话已关闭");
        return session.openTab(url, Objects.requireNonNull(nodeId));
    }

    public String switchTabProxy(String tabId, @Nullable String nodeId) {
        if (closed.get()) throw new IllegalStateException("浏览器会话已关闭");
        return session.switchTabProxy(Objects.requireNonNull(tabId), nodeId);
    }

    public void reload() {
        if (closed.get()) throw new IllegalStateException("浏览器会话已关闭");
        session.reloadActive();
    }

    public BrowserProfileId profileId() {
        return new BrowserProfileId(session.browserInfo().profileId());
    }

    public BrowserEnvironmentMode environmentMode() {
        return session.browserInfo().environmentMode();
    }

    public tools.jackson.databind.JsonNode evaluate(String expression) {
        if (closed.get()) throw new IllegalStateException("浏览器会话已关闭");
        return session.evaluate(java.util.Objects.requireNonNull(expression));
    }

    public BrowserResource loadResource(String url, String contentTypePrefix) {
        if (closed.get()) { throw new IllegalStateException("浏览器会话已关闭"); }
        return session.loadResource(url, contentTypePrefix);
    }

    BrowserSession session() {
        return session;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) release.run();
    }

    @Override
    public String toString() {
        return "RemoteBrowserSession[" + sessionId() + "]";
    }
}
