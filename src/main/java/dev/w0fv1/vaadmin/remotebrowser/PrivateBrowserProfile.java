package dev.w0fv1.vaadmin.remotebrowser;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

public final class PrivateBrowserProfile implements AutoCloseable {
    private enum State { AVAILABLE, OPEN, CLOSED }

    private final BrowserSessionManager manager;
    private final BrowserProfileLease lease;
    private final AtomicReference<State> state = new AtomicReference<>(State.AVAILABLE);

    PrivateBrowserProfile(BrowserSessionManager manager, BrowserProfileLease lease) {
        this.manager = manager;
        this.lease = lease;
    }

    public RemoteBrowserSession open(String url, BrowserProxyMode proxyMode) {
        Objects.requireNonNull(proxyMode);
        if (!state.compareAndSet(State.AVAILABLE, State.OPEN)) {
            throw new IllegalStateException("私密浏览器配置已在使用或已关闭");
        }
        BrowserProfileLease sessionLease = new BrowserProfileLease(
                lease.directory(), lease.environment(), this::release);
        try {
            return manager.openPrivate(sessionLease, url, proxyMode);
        } catch (RuntimeException failure) {
            sessionLease.close();
            throw failure;
        }
    }

    private void release() {
        if (!state.compareAndSet(State.OPEN, State.AVAILABLE)) {
            lease.close();
        }
    }

    @Override
    public void close() {
        if (state.getAndSet(State.CLOSED) == State.AVAILABLE) {
            lease.close();
        }
    }
}
