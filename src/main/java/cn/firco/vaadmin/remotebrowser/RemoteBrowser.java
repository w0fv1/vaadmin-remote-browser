package cn.firco.vaadmin.remotebrowser;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.file.Path;
import java.util.Objects;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RemoteBrowser {
    static RemoteBrowser create(BrowserRuntimeProperties properties) {
        return create(properties, null);
    }

    static RemoteBrowser create(BrowserRuntimeProperties properties, BrowserProxyProvider proxies) {
        ObjectMapper mapper = new ObjectMapper();
        return new BrowserSessionManager(new BrowserRuntime(properties, mapper), properties,
                new BrowserEnvironmentStore(properties, mapper), mapper, proxies);
    }
    List<BrowserProfileId> profiles();

    BrowserEnvironmentProfile environment(BrowserProfileId profileId);

    void saveEnvironment(BrowserEnvironmentProfile environment);

    default Optional<BrowserProxyProvider> proxyProvider() {
        return Optional.empty();
    }

    RemoteBrowserSession open(BrowserProfileId profileId, String url);

    /** Opens a persistent profile with an explicit proxy policy. */
    default RemoteBrowserSession open(BrowserProfileId profileId, String url, BrowserProxyMode proxyMode) {
        if (proxyMode != BrowserProxyMode.SYSTEM) throw new UnsupportedOperationException("此实现不支持持久会话代理配置");
        return open(profileId, url);
    }


    default RemoteBrowserSession openPrivate(BrowserProfileId templateProfile, String url) {
        return openPrivate(templateProfile, url, BrowserProxyMode.SYSTEM);
    }

    RemoteBrowserSession openPrivate(BrowserProfileId templateProfile, String url, BrowserProxyMode proxyMode);

    default RemoteBrowserSession openPrivate(BrowserProfileId templateProfile, String url, URI proxyEndpoint) {
        Objects.requireNonNull(proxyEndpoint);
        throw new UnsupportedOperationException("此实现不支持指定代理端点");
    }

    RemoteBrowserSession openWindow(UUID windowId, String url, BrowserProxyMode proxyMode);

    default RemoteBrowserSession openWindow(
            UUID windowId, String url, BrowserProxyMode proxyMode, @Nullable String nodeId) {
        if (nodeId != null) throw new UnsupportedOperationException("此实现不支持窗口代理节点");
        return openWindow(windowId, url, proxyMode);
    }

    Path windowRoot();

    void deleteWindow(UUID windowId);

    default BrowserResource loadResource(String url, String contentTypePrefix, BrowserProxyMode proxyMode) {
        try (RemoteBrowserSession session = openPrivate(BrowserProfileId.DEFAULT, "about:blank", proxyMode)) {
            return session.loadResource(url, contentTypePrefix);
        }
    }

    boolean isOpen(BrowserProfileId profileId);

    String attachPage(String pageId);

    String streamPath();
}
