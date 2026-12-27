package cn.firco.vaadmin.remotebrowser;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

final class BrowserProxyContexts implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(BrowserProxyContexts.class.getName());
    private final ChromeBrowser browser;
    private final ObjectMapper mapper;
    private final BrowserProxyProvider provider;
    private final BrowserProxyProvider.Lease profileLease;
    private final Map<String, Context> contexts = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    BrowserProxyContexts(ChromeBrowser browser, ObjectMapper mapper, BrowserProxyProvider provider,
                         BrowserProxyProvider.Lease profileLease) {
        this.browser = browser;
        this.mapper = mapper;
        this.provider = provider;
        this.profileLease = profileLease;
    }

    String create(String nodeId) {
        if (provider == null || closed.get()) throw new IllegalStateException("代理不可用");
        return create(nodeId, provider.acquire(nodeId));
    }

    String create(URI endpoint) {
        return create(null, fixed(endpoint));
    }

    private String create(String nodeId, BrowserProxyProvider.Lease lease) {
        String contextId;
        try {
            ObjectNode parameters = mapper.createObjectNode();
            parameters.put("disposeOnDetach", true);
            parameters.put("proxyServer", proxyAddress(lease.endpoint()));
            parameters.put("proxyBypassList", "<-loopback>");
            contextId = browser.call("Target.createBrowserContext", parameters).path("browserContextId").asString();
            contexts.put(contextId, new Context(nodeId, lease));
        } catch (RuntimeException failure) {
            release(lease);
            throw failure;
        }
        if (closed.get()) {
            dispose(contextId);
            throw new IllegalStateException("浏览器会话已关闭");
        }
        return contextId;
    }

    boolean contains(String contextId) {
        return contexts.containsKey(contextId);
    }

    String node(String contextId) {
        Context context = contexts.get(contextId);
        return context == null ? null : context.nodeId();
    }

    void disposeIfEmpty(String contextId) {
        if (!contexts.containsKey(contextId)) return;
        for (JsonNode target : browser.call("Target.getTargets", null).path("targetInfos")) {
            if ("page".equals(target.path("type").asString())
                    && contextId.equals(target.path("browserContextId").asString())) return;
        }
        dispose(contextId);
    }

    void dispose(String contextId) {
        Context context = contexts.remove(contextId);
        if (context == null) return;
        try {
            if (browser.isOpen()) {
                browser.call("Target.disposeBrowserContext", mapper.createObjectNode().put("browserContextId", contextId));
            }
        } finally {
            release(context.lease());
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        contexts.keySet().forEach(contextId -> {
            Context context = contexts.remove(contextId);
            if (context != null) release(context.lease());
        });
        if (profileLease != null) release(profileLease);
    }

    static BrowserProxyProvider.Lease fixed(URI endpoint) {
        proxyAddress(endpoint);
        return new BrowserProxyProvider.Lease() {
            @Override public URI endpoint() { return endpoint; }
            @Override public void close() {}
        };
    }

    static String proxyAddress(URI endpoint) {
        String scheme = endpoint.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("socks5"))
                || endpoint.getHost() == null || endpoint.getPort() < 1 || endpoint.getPort() > 65535
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !endpoint.getPath().isEmpty()) {
            throw new IllegalArgumentException("代理端点需要 HTTP 或 SOCKS5 地址和端口");
        }
        return endpoint.toASCIIString();
    }

    private static void release(BrowserProxyProvider.Lease lease) {
        try {
            lease.close();
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "关闭浏览器代理失败", failure);
        }
    }

    private record Context(String nodeId, BrowserProxyProvider.Lease lease) {}
}
