package io.github.apple050620312.lightcone.benchmark.loadgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OptionsTest {
    @TempDir
    Path dir;

    private String[] args(String host, String port, String runId) {
        return new String[] {"--host", host, "--port", port, "--run-dir", dir.toString(), "--run-id", runId,
            "--t0-unix-ms", "1798452000000"};
    }

    @Test
    void acceptsContractArguments() {
        Options options = Options.parse(args("127.0.0.1", "25565", "001_A_S3-example"));
        assertEquals(new Options(25565, dir, "001_A_S3-example", 1798452000000L), options);
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "0.0.0.0", "::1", "127.0.0.2", "127.1", "192.168.1.10", "example.com",
        "127.0.0.1.example.com", " 127.0.0.1", "2130706433", ""})
    void rejectsEveryOtherHost(String host) {
        assertThrows(IllegalArgumentException.class, () -> Options.parse(args(host, "25565", "001_A_S3")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "65536", "-1", "x", "", "99999999999999999999"})
    void rejectsBadPort(String port) {
        assertThrows(IllegalArgumentException.class, () -> Options.parse(args("127.0.0.1", port, "001_A_S3")));
    }

    @Test
    void rejectsMissingUnknownAndRepeatedArguments() {
        assertThrows(IllegalArgumentException.class, () -> Options.parse(new String[] {"--host", "127.0.0.1"}));
        assertThrows(IllegalArgumentException.class, () -> Options.parse(new String[] {"--host"}));
        assertThrows(IllegalArgumentException.class, () -> Options.parse(new String[] {"--allow-remote", "true"}));
        assertThrows(IllegalArgumentException.class,
            () -> Options.parse(new String[] {"--host", "127.0.0.1", "--host", "127.0.0.1"}));
        assertThrows(IllegalArgumentException.class, () -> Options.parse(args("127.0.0.1", "25565", "run1")));
    }
}
