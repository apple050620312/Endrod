package lightcone.audit;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** 進入點。選項寫在 {@code -javaagent:ownership-audit.jar=} 之後，以逗號分開。 */
public final class AuditAgent {

    private static final long WRITE_INTERVAL_MILLIS = 15_000L;
    private static final Set<String> OPTIONS = Set.of("out", "allow", "reads", "fault");

    private AuditAgent() {}

    public static void premain(final String arguments, final Instrumentation instrumentation) throws IOException {
        final Map<String, String> options = parse(arguments);
        final AllowList allowList = new AllowList();
        try (InputStream in = AuditAgent.class.getResourceAsStream("/allow.txt")) {
            allowList.load(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList(), "allow.txt");
        }
        if (options.containsKey("allow")) {
            final Path extra = Path.of(options.get("allow"));
            allowList.load(Files.readAllLines(extra), extra.toString());
        }
        final String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        final Report report = new Report(allowList, Path.of(options.getOrDefault("out", "logs/ownership-audit-" + time + ".txt")));
        final AuditTransformer transformer = new AuditTransformer(
            Targets.server(), report, "true".equals(options.get("reads")), "ownership".equals(options.get("fault"))
        );
        // 順序不能對調：ServerModel 會載入伺服器的類別，先載入的就不會被改寫
        instrumentation.addTransformer(transformer);
        Auditor.install(new ServerModel(), report);

        final Thread writer = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(WRITE_INTERVAL_MILLIS);
                } catch (final InterruptedException ex) {
                    return;
                }
                report.write();
            }
        }, "Ownership Audit Writer");
        writer.setDaemon(true);
        writer.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            transformer.reportMissing(instrumentation.getAllLoadedClasses());
            report.finish();
        }, "Ownership Audit Report"));
        Report.print("AUDIT 已啟用" + (options.isEmpty() ? "" : " " + options));
    }

    private static Map<String, String> parse(final String arguments) {
        final Map<String, String> options = new HashMap<>();
        if (arguments == null || arguments.isBlank()) {
            return options;
        }
        for (final String option : arguments.split(",")) {
            final String[] parts = option.split("=", 2);
            if (parts.length != 2 || !OPTIONS.contains(parts[0])) {
                throw new IllegalArgumentException("不認得的選項：" + option);
            }
            options.put(parts[0], parts[1]);
        }
        return options;
    }
}
