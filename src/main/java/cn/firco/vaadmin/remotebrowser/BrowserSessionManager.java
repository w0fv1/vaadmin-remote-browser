package cn.firco.vaadmin.remotebrowser;

import jakarta.annotation.PreDestroy;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

final class BrowserSessionManager implements RemoteBrowser {
    private static final Logger log = LoggerFactory.getLogger(BrowserSessionManager.class);
    private static final BrowserProfileId DEFAULT_PROFILE = BrowserProfileId.DEFAULT;

    private final BrowserRuntime runtime;
    private final BrowserRuntimeProperties properties;
    private final BrowserEnvironmentStore environments;
    private final BrowserProfileRegistry profiles;
    private final ObjectMapper mapper;
    private final BrowserProxyProvider proxies;
    private final Map<String, BrowserSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, SharedSession> sharedSessions = new ConcurrentHashMap<>();

    BrowserSessionManager(
            BrowserRuntime runtime,
            BrowserRuntimeProperties properties,
            BrowserEnvironmentStore environments,
            ObjectMapper mapper) {
        this(runtime, properties, environments, mapper, null);
    }

    BrowserSessionManager(
            BrowserRuntime runtime,
            BrowserRuntimeProperties properties,
            BrowserEnvironmentStore environments,
            ObjectMapper mapper,
            BrowserProxyProvider proxies) {
        this.runtime = runtime;
        this.proxies = proxies;
        this.properties = properties;
        this.environments = environments;
        this.profiles = new BrowserProfileRegistry(properties.profileRoot(), environments);
        this.mapper = mapper;
    }

    @Override
    public Optional<BrowserProxyProvider> proxyProvider() {
        return Optional.ofNullable(proxies);
    }

    private String defaultNode(BrowserProfileId profileId, BrowserProxyMode proxyMode) {
        if (proxyMode == BrowserProxyMode.DIRECT || proxies == null) return null;
        return proxies.defaultNode(profileId);
    }

    @Override
    public List<BrowserProfileId> profiles() {
        return environments.profileIds();
    }

    @Override
    public BrowserEnvironmentProfile environment(BrowserProfileId profileId) {
        return environments.read(profileId);
    }

    @Override
    public void saveEnvironment(BrowserEnvironmentProfile environment) {
        environments.save(environment);
    }

    @Override
    public String attachPage(String pageId) {
        for (BrowserSession session : sessions.values()) {
            if (session.state().tabs().stream().anyMatch(tab -> tab.id().equals(pageId)) && session.attachPage(pageId)) {
                return session.id();
            }
        }
        throw new java.util.NoSuchElementException("页面已关闭");
    }

    @Override
    public String streamPath() {
        return properties.websocketPath();
    }

    @Override
    public boolean isOpen(BrowserProfileId profileId) {
        SharedSession shared = sharedSessions.get(profileId.value());
        return shared != null && shared.session.isAvailable();
    }

    RemoteBrowserSession openDefault(String url) {
        return open(DEFAULT_PROFILE, url);
    }

    @Override
    public RemoteBrowserSession open(BrowserProfileId profileId, String url) {
        return open(profileId, url, BrowserProxyMode.SYSTEM);
    }

    @Override
    public synchronized RemoteBrowserSession open(BrowserProfileId profileId, String url, BrowserProxyMode proxyMode) {
        Objects.requireNonNull(proxyMode);
        String nodeId = defaultNode(profileId, proxyMode);
        SharedSession shared = sharedSessions.get(profileId.value());
        if (shared != null && !shared.session.isAvailable()) {
            sharedSessions.remove(profileId.value());
            sessions.remove(shared.session.id());
            shared.session.close();
            shared = null;
        }
        if (shared != null && (shared.proxyMode != proxyMode || !Objects.equals(shared.nodeId, nodeId)))
            throw new IllegalStateException("该配置已有不同代理模式的会话，请先关闭后重试");
        if (shared == null) {
            BrowserSession session = createSession(profiles.acquire(profileId.value()), url, proxyMode, proxyLease(nodeId));
            shared = new SharedSession(session, proxyMode, nodeId);
            sharedSessions.put(profileId.value(), shared);
            sessions.put(session.id(), session);
        }
        shared.references++;
        SharedSession leased = shared;
        return new RemoteBrowserSession(leased.session, () -> release(profileId.value(), leased.session));
    }

    BrowserSession require(String id) {
        BrowserSession session = sessions.get(id);
        if (session == null) throw new IllegalArgumentException("浏览器会话不存在");
        return session;
    }

    @Override
    public RemoteBrowserSession openPrivate(BrowserProfileId templateProfile, String url, BrowserProxyMode proxyMode) {
        String nodeId = defaultNode(templateProfile, proxyMode);
        return openExclusive(profiles.acquirePrivate(environments.read(templateProfile)), url, proxyMode, proxyLease(nodeId));
    }

    @Override
    public RemoteBrowserSession openPrivate(BrowserProfileId templateProfile, String url, URI proxyEndpoint) {
        BrowserProxyProvider.Lease proxyLease = BrowserProxyContexts.fixed(proxyEndpoint);
        return openExclusive(profiles.acquirePrivate(environments.read(templateProfile)), url,
                BrowserProxyMode.SYSTEM, () -> proxyLease);
    }

    @Override
    public RemoteBrowserSession openWindow(UUID windowId, String url, BrowserProxyMode proxyMode) {
        return openWindow(windowId, url, proxyMode, null);
    }

    @Override
    public RemoteBrowserSession openWindow(
            UUID windowId, String url, BrowserProxyMode proxyMode, @Nullable String nodeId) {
        Objects.requireNonNull(proxyMode);
        if (proxyMode == BrowserProxyMode.DIRECT && nodeId != null) {
            throw new IllegalArgumentException("直连模式不能指定代理节点");
        }
        return openExclusive(profiles.acquireWindow(windowId), url, proxyMode, proxyLease(nodeId));
    }

    @Override
    public Path windowRoot() {
        return profiles.windowRoot();
    }

    @Override
    public void deleteWindow(UUID windowId) {
        profiles.deleteWindow(windowId);
    }

    private RemoteBrowserSession openExclusive(
            BrowserProfileLease lease, String url, BrowserProxyMode proxyMode,
            Supplier<BrowserProxyProvider.Lease> proxy) {
        BrowserSession session = createSession(lease, url, proxyMode, proxy);
        sessions.put(session.id(), session);
        return new RemoteBrowserSession(session, () -> closeExclusive(session));
    }

    private void closeExclusive(BrowserSession session) {
        sessions.remove(session.id());
        session.close();
    }

    private Supplier<BrowserProxyProvider.Lease> proxyLease(@Nullable String nodeId) {
        if (nodeId == null) return null;
        return () -> {
            if (proxies == null) throw new IllegalStateException("未配置浏览器代理节点");
            return proxies.acquire(nodeId);
        };
    }

    private BrowserSession createSession(
            BrowserProfileLease lease, String url, BrowserProxyMode proxyMode,
            Supplier<BrowserProxyProvider.Lease> proxy) {
        ChromeBrowser browser = null;
        BrowserSession session = null;
        BrowserProxyProvider.Lease proxyLease = null;
        try {
            if (proxy != null) proxyLease = Objects.requireNonNull(proxy.get(), "代理节点未返回连接");
            browser = proxyLease == null
                    ? runtime.launch(lease.directory(), lease.environment(), proxyMode)
                    : runtime.launch(lease.directory(), lease.environment(), proxyMode,
                            Objects.requireNonNull(proxyLease.endpoint(), "代理节点未返回地址"));
            session = new BrowserSession(
                    UUID.randomUUID().toString(),
                    browser,
                    mapper,
                    properties.mode(),
                    properties.channel(),
                    properties.mediaPolicy(),
                    lease,
                    runtime.userAgent(),
                    proxies,
                    proxyLease);
            session.initialize(url);
            return session;
        } catch (RuntimeException failure) {
            log.error("浏览器会话启动失败，配置 {}", lease.profileId(), failure);
            if (session != null) {
                session.close();
            } else {
                if (browser != null) {
                    try {
                        browser.close();
                    } catch (RuntimeException closeFailure) {
                        log.warn("启动失败后无法关闭浏览器", closeFailure);
                    }
                }
                try {
                    if (proxyLease != null) proxyLease.close();
                } catch (RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                } finally {
                    lease.close();
                }
            }
            String message = "浏览器会话初始化失败";
            if (browser == null) {
                message = "无法启动真实 Chrome";
            }
            throw new IllegalStateException(message + "，配置 " + lease.profileId(), failure);
        }
    }

    private void release(String profileId, BrowserSession session) {
        BrowserSession closing = null;
        synchronized (this) {
            SharedSession shared = sharedSessions.get(profileId);
            if (shared == null || shared.session != session) return;
            shared.references--;
            if (shared.references <= 0) {
                sharedSessions.remove(profileId);
                sessions.remove(session.id());
                closing = session;
            }
        }
        if (closing != null) {
            closing.close();
        }
    }

    @PreDestroy
    void shutdown() {
        List<BrowserSession> closing;
        synchronized (this) {
            closing = List.copyOf(sessions.values());
            sharedSessions.clear();
            sessions.clear();
        }
        closing.forEach(BrowserSession::close);
    }

    private static final class SharedSession {
        private final BrowserSession session;
        private int references;
        private final BrowserProxyMode proxyMode;
        private final String nodeId;

        private SharedSession(BrowserSession session, BrowserProxyMode proxyMode, String nodeId) {
            this.nodeId = nodeId;
            this.session = session;
            this.proxyMode = proxyMode;
        }
    }
}
