package dev.w0fv1.vaadmin.remotebrowser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class ChromeProcessTest {
    @TempDir
    Path profile;

    @Test
    void portTimeoutPreservesTheLastFileReadException() {
        Process process = mock(Process.class);
        when(process.isAlive()).thenReturn(true);
        try (BrowserOutputCollector output = new BrowserOutputCollector(InputStream.nullInputStream())) {
            assertThatThrownBy(() -> ChromeProcess.awaitPort(process, profile.resolve("DevToolsActivePort"),
                    Duration.ofMillis(100), output))
                    .isInstanceOf(IllegalStateException.class)
                    .hasCauseInstanceOf(NoSuchFileException.class);
        }
    }
}
