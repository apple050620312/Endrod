package lightcone.audit;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 收集違規。相同位置與堆疊合併計數。 */
final class Report {

    /** 同一位置超過這個次數後，只抽樣取堆疊；次數仍全部計入。 */
    private static final int FULL_STACKS = 256;
    private static final int SAMPLE = 64;
    private static final int MAX_STACKS_PER_GROUP = 200;
    private static final int KEY_FRAMES = 40;
    /** 全域區域每秒就有 20 次，比這還少代表伺服器沒有正常執行。 */
    private static final int MIN_UNITS = 200;
    /** 每種違規最多記錄幾次對方的堆疊；取別人的堆疊要停住整個程序。 */
    private static final int OTHER_STACKS = 2;

    private record Key(int kinds, int site) {}

    private static final class Entry {
        final StackTraceElement[] stack;
        final String thread;
        final String example;
        final AllowList.Rule allowed;
        String other;
        long count;

        Entry(final StackTraceElement[] stack, final String thread, final String example, final AllowList.Rule allowed) {
            this.stack = stack;
            this.thread = thread;
            this.example = example;
            this.allowed = allowed;
        }
    }

    private static final class Group {
        final Map<Integer, Entry> entries = new LinkedHashMap<>();
        Entry last;
        long seen;
        int otherStacks;
    }

    private final Map<Key, Group> groups = new LinkedHashMap<>();
    private final AllowList allowList;
    private final Path file;
    private final List<String> notes = new ArrayList<>();
    private Throwable firstError;
    private boolean changed;

    /** @param file {@code null} 代表不寫檔 */
    Report(final AllowList allowList, final Path file) {
        this.allowList = allowList;
        this.file = file;
    }

    /** 工具本身的問題，例如找不到掛勾。 */
    synchronized void note(final String text) {
        if (this.notes.size() < 200) {
            this.notes.add(text);
        }
        this.changed = true;
    }

    synchronized void internalError(final Throwable thr) {
        if (this.firstError == null) {
            this.firstError = thr;
        }
        this.changed = true;
    }

    void add(final int kinds, final int site, final ThreadState state, final ThreadState other, final Object root, final WorldModel model) {
        final Key key = new Key(kinds, site);
        final Group group;
        synchronized (this) {
            this.changed = true;
            group = this.groups.computeIfAbsent(key, ignored -> new Group());
            if (group.last != null && ++group.seen > FULL_STACKS && group.seen % SAMPLE != 0) {
                this.count(group.last);
                return;
            }
        }
        final StackTraceElement[] stack = stack(new Throwable().getStackTrace());
        final int hash = Arrays.hashCode(Arrays.copyOf(stack, Math.min(stack.length, KEY_FRAMES)));
        synchronized (this) {
            Entry entry = group.entries.get(hash);
            if (entry == null) {
                if (group.entries.size() >= MAX_STACKS_PER_GROUP) {
                    this.count(group.last);
                    return;
                }
                final AllowList.Rule rule = this.allowList.find(Violation.names(kinds), Sites.get(site).target(), stack);
                entry = new Entry(stack, state.thread.getName(), model.describe(root), rule);
                group.entries.put(hash, entry);
                if (other != null && rule == null && group.otherStacks++ < OTHER_STACKS) {
                    entry.other = other.thread.getName() + "\n" + format(other.thread.getStackTrace(), 14);
                }
            }
            group.last = entry;
            this.count(entry);
        }
    }

    private void count(final Entry entry) {
        ++entry.count;
        if (entry.allowed != null) {
            ++entry.allowed.hits;
        }
    }

    private static StackTraceElement[] stack(final StackTraceElement[] full) {
        int start = 0;
        while (start < full.length && isOwnFrame(full[start])) {
            ++start;
        }
        return Arrays.copyOfRange(full, start, full.length);
    }

    private static boolean isOwnFrame(final StackTraceElement element) {
        return element.getClassName().equals(Report.class.getName()) || element.getClassName().equals(Auditor.class.getName());
    }

    /** 例如 {@code AUDIT 違規 3 種 128 次，已允許 2 種 40 次}。一種是同一個位置的同一組違規。 */
    synchronized String summary() {
        final long[] bad = this.totals(false);
        final long[] allowed = this.totals(true);
        final StringBuilder text = new StringBuilder("AUDIT 違規 " + bad[0] + " 種 " + bad[1] + " 次，已允許 " + allowed[0] + " 種 " + allowed[1] + " 次");
        if (Auditor.UNITS.sum() == 0L || Auditor.CHECKS.sum() == 0L) {
            text.append("；工具沒有生效，結果不可以採用");
        } else if (Auditor.UNITS.sum() < MIN_UNITS) {
            text.append("；區域只執行 ").append(Auditor.UNITS.sum()).append(" 次，伺服器可能提早停止，結果不可以採用");
        }
        if (this.firstError != null) {
            text.append("；工具內部錯誤 ").append(Auditor.ERRORS.sum()).append(" 次");
        }
        if (!this.notes.isEmpty()) {
            text.append("；工具警告 ").append(this.notes.size()).append(" 則");
        }
        return text.toString();
    }

    private long[] totals(final boolean allowed) {
        final long[] totals = new long[2];
        for (final Group group : this.groups.values()) {
            long count = 0L;
            for (final Entry entry : group.entries.values()) {
                count += (entry.allowed != null) == allowed ? entry.count : 0L;
            }
            totals[0] += count == 0L ? 0 : 1;
            totals[1] += count;
        }
        return totals;
    }

    synchronized String text() {
        final StringBuilder text = new StringBuilder(this.summary()).append('\n');
        text.append("完整檢查 ").append(Auditor.CHECKS.sum()).append(" 次，區域執行 ").append(Auditor.UNITS.sum()).append(" 次，插入位置 ").append(Sites.count()).append(" 個\n");
        for (final String note : this.notes) {
            text.append("工具警告：").append(note).append('\n');
        }
        if (this.firstError != null) {
            text.append("工具內部錯誤：").append(this.firstError).append('\n').append(format(this.firstError.getStackTrace(), 20));
        }
        text.append("\n===== 違規 =====\n");
        this.append(text, false);
        text.append("\n===== 已允許 =====\n");
        for (final AllowList.Rule rule : this.allowList.rules) {
            text.append(rule.hits).append(" 次  ").append(rule).append("\n    理由：").append(rule.reason).append('\n');
        }
        return text.toString();
    }

    private void append(final StringBuilder text, final boolean allowed) {
        final List<Map.Entry<Key, Group>> sorted = new ArrayList<>(this.groups.entrySet());
        final Map<Key, Long> counts = new LinkedHashMap<>();
        for (final Map.Entry<Key, Group> group : sorted) {
            counts.put(group.getKey(), group.getValue().entries.values().stream().filter(e -> e.allowed != null == allowed).mapToLong(e -> e.count).sum());
        }
        sorted.sort(Comparator.comparingLong((Map.Entry<Key, Group> e) -> counts.get(e.getKey())).reversed());
        int index = 0;
        for (final Map.Entry<Key, Group> group : sorted) {
            final long count = counts.get(group.getKey());
            if (count == 0L) {
                continue;
            }
            final Sites.Site site = Sites.get(group.getKey().site());
            final List<Entry> entries = group.getValue().entries.values().stream().filter(e -> e.allowed != null == allowed)
                .sorted(Comparator.comparingLong((Entry e) -> e.count).reversed()).toList();
            text.append("\n[").append(++index).append("] ").append(String.join("＋", Violation.names(group.getKey().kinds()))).append("  ").append(count).append(" 次，")
                .append(entries.size()).append(" 種堆疊\n    寫入 ").append(site.target()).append("\n    位置 ").append(site.method()).append(':').append(site.line()).append('\n');
            for (final Entry entry : entries.subList(0, Math.min(4, entries.size()))) {
                text.append("  -- ").append(entry.count).append(" 次，執行緒 ").append(entry.thread).append("，對象 ").append(entry.example).append('\n').append(format(entry.stack, 30));
                if (entry.other != null) {
                    text.append("     對方 ").append(entry.other);
                }
            }
        }
    }

    private static String format(final StackTraceElement[] stack, final int limit) {
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < Math.min(stack.length, limit); ++i) {
            text.append("       ").append(stack[i].getClassName()).append('.').append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber()).append('\n');
        }
        return text.toString();
    }

    /** 程序被強制停止時仍留得住結果，所以執行期間也會定期寫檔。 */
    void write() {
        final String text;
        synchronized (this) {
            if (!this.changed || this.file == null) {
                return;
            }
            this.changed = false;
            text = this.text();
        }
        try {
            Files.createDirectories(this.file.toAbsolutePath().getParent());
            Files.writeString(this.file, text);
        } catch (final IOException ex) {
            print("AUDIT 無法寫入 " + this.file + "：" + ex);
        }
    }

    void finish() {
        this.changed = true;
        this.write();
        print(this.summary() + (this.file == null ? "" : "，報告 " + this.file.toAbsolutePath()));
    }

    /** 關閉伺服器後 {@code System.out} 可能已經接到關閉的記錄器，所以直接寫到標準輸出。 */
    static void print(final String line) {
        final PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        out.println(line);
    }
}
