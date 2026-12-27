package cn.firco.vaadmin.remotebrowser;

import java.net.URI;
import java.util.List;
import java.util.Optional;

public interface BrowserProxyProvider {
    List<Node> nodes();

    Optional<String> defaultNode(BrowserProfileId profileId);

    void saveDefaultNode(BrowserProfileId profileId, Optional<String> nodeId);

    Lease acquire(String nodeId);

    record Node(String id, String name) {}

    interface Lease extends AutoCloseable {
        URI endpoint();

        @Override
        void close();
    }
}
