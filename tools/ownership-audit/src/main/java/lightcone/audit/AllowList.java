package lightcone.audit;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 已知無害的情況。每行是 {@code 種類 | 被寫入的欄位 | 堆疊中必須出現的方法 | 理由}。
 *
 * <p>種類可以用「、」列出多個，違規的所有種類都要在裡面。欄位與方法的結尾可以用 {@code *}。
 * 方法可以用 {@code <} 列出多個，全部都要出現在堆疊中。理由不可以省略。
 */
final class AllowList {

    static final class Rule {
        final Set<String> kinds;
        final String target;
        final List<String> methods;
        final String reason;
        long hits;

        private Rule(final Set<String> kinds, final String target, final List<String> methods, final String reason) {
            this.kinds = kinds;
            this.target = target;
            this.methods = methods;
            this.reason = reason;
        }

        private boolean matches(final List<String> kinds, final String target, final StackTraceElement[] stack) {
            if (!this.kinds.containsAll(kinds) || !AllowList.matches(this.target, target)) {
                return false;
            }
            for (final String method : this.methods) {
                boolean found = false;
                for (final StackTraceElement element : stack) {
                    if (AllowList.matches(method, element.getClassName() + "." + element.getMethodName())) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public String toString() {
            return String.join("、", this.kinds) + " | " + this.target + " | " + String.join(" < ", this.methods);
        }
    }

    final List<Rule> rules = new ArrayList<>();

    void load(final Iterable<String> lines, final String source) {
        int number = 0;
        for (final String line : lines) {
            ++number;
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            final String[] parts = line.split("\\|", 4);
            if (parts.length != 4 || parts[3].isBlank() || parts[1].isBlank() || parts[2].isBlank()) {
                throw new IllegalArgumentException(source + " 第 " + number + " 行要有種類、欄位、方法與理由：" + line);
            }
            this.rules.add(new Rule(Set.of(split(parts[0], "、")), parts[1].trim(), List.of(split(parts[2], "<(?!init>|clinit>)")), parts[3].trim()));
        }
    }

    Rule find(final List<String> kinds, final String target, final StackTraceElement[] stack) {
        for (final Rule rule : this.rules) {
            if (rule.matches(kinds, target, stack)) {
                return rule;
            }
        }
        return null;
    }

    private static String[] split(final String text, final String separator) {
        final String[] parts = text.split(separator);
        for (int i = 0; i < parts.length; ++i) {
            parts[i] = parts[i].trim();
        }
        return parts;
    }

    private static boolean matches(final String pattern, final String text) {
        return pattern.endsWith("*") ? text.startsWith(pattern.substring(0, pattern.length() - 1)) : text.equals(pattern);
    }
}
