package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.Locale;

public enum ErrorCode {
    BAD_REQUEST,
    BAD_STATE,
    BUSY,
    SCENARIO_MISMATCH,
    STRUCTURE_MISMATCH,
    START_IN_PAST,
    SPAWN_FAILED,
    TELEPORT_FAILED,
    IO_ERROR,
    TIMEOUT,
    ABORTED,
    INTERNAL;

    public String id() {
        return this.name().toLowerCase(Locale.ROOT);
    }
}
