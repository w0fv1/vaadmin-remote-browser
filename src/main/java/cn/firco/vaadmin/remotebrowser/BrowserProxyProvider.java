package cn.firco.vaadmin.remotebrowser;

import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.List;

public interface BrowserProxyProvider {
    List<Node> nodes();

    @Nullable String defaultNode(BrowserProfileId profileId);

    void saveDefaultNode(BrowserProfileId profileId, @Nullable String nodeId);

    Lease acquire(String nodeId);

    record Node(String id, String name) {}

    interface Lease extends AutoCloseable {
        URI endpoint();

        @Override
        void close();
    }
}
