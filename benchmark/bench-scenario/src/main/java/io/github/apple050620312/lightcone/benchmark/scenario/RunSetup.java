package io.github.apple050620312.lightcone.benchmark.scenario;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/** 從啟動參數找到 run 目錄並讀取情境。任何問題都是 {@code scenario_mismatch}。 */
public record RunSetup(Path runDir, String runId, Scenario scenario) {

    public static RunSetup load(final String runDir, final String runId) {
        if (runDir == null || runId == null || !runId.matches("[0-9]{3}_[A-Z]_[A-Za-z0-9]+(-[A-Za-z0-9]+)*")) {
            throw mismatch("沒有設定 -Dbench.runDir 與 -Dbench.runId，或 runId 格式錯誤", null);
        }
        try {
            final Path dir = Path.of(runDir);
            return new RunSetup(dir, runId, Scenario.parse(Files.readString(dir.resolve("scenario.json"))));
        } catch (final IOException | InvalidPathException e) {
            throw mismatch("讀不到 scenario.json：" + e.getClass().getSimpleName(), e);
        } catch (final IllegalArgumentException e) {
            throw mismatch("scenario.json 不合格：" + e.getMessage(), e);
        }
    }

    public Flows flows(final ServerOps ops, final RunClock clock) {
        try {
            ops.validate(this.scenario);
            return new Flows(new ScenarioPlan(this.scenario), ops, clock, this.runDir, this.runId);
        } catch (final IllegalArgumentException e) {
            throw mismatch("scenario.json 不合格：" + e.getMessage(), e);
        }
    }

    private static BenchException mismatch(final String message, final Throwable cause) {
        return new BenchException(ErrorCode.SCENARIO_MISMATCH, message, false, cause);
    }
}
