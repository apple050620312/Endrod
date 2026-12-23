#!/bin/bash
# 編譯工具、執行離線測試，產生 .cache/ownership-audit/ownership-audit.jar。
# 用法：build.sh [--plugins]    --plugins 另外編譯故意放錯（audit-faults.jar）與一般遊玩（audit-play.jar）的測試外掛
set -eo pipefail
HERE=$(cd "$(dirname "$0")" && pwd -W 2>/dev/null || pwd)
ROOT=${HERE%/tools/ownership-audit}
OUT=${AUDIT_OUT:-$ROOT/.cache/ownership-audit}
BASE=${AUDIT_BASE:-$ROOT/.cache/devbase-next}
JDK=${AUDIT_JDK:-$ROOT/.cache/gradle/jdks/eclipse_adoptium-25-amd64-windows.2}
JUNIT=$ROOT/.cache/parallel-lab/lib/junit.jar
PYTHON=$ROOT/.venv/Scripts/python.exe
SERVER=$BASE/$("$PYTHON" -I -c "import json,sys; print(json.load(open(sys.argv[1], encoding='utf-8')).get('jar', 'server.jar'))" "$BASE/base.json" | tr -d '\r')
CP="$SERVER;$("$PYTHON" -I -c "import json,sys; print(';'.join(json.load(open(sys.argv[1], encoding='utf-8'))['libs']))" "$BASE/base.json" | tr -d '\r')"

compile() { # 輸出資料夾 classpath 來源...
  local out=$1 cp=$2; shift 2
  rm -rf "$out"; mkdir -p "$out"
  printf '"%s"\n' "-cp" "${cp//\\//}" > "$OUT/javac.args"
  "$JDK/bin/javac" -J-Xmx512m -J-XX:ActiveProcessorCount=2 -J-Dstderr.encoding=UTF-8 --release 25 -encoding UTF-8 -Xlint:all,-classfile,-processing -proc:none -d "$out" "@$OUT/javac.args" "$@"
}

mkdir -p "$OUT"
cd "$HERE"
compile "$OUT/classes" "$CP" $(find src/main/java -name '*.java')
cp src/main/resources/* "$OUT/classes/"
printf 'Premain-Class: lightcone.audit.AuditAgent\n' > "$OUT/manifest.txt"
# 先寫到新檔再換名稱：執行中的伺服器可能正在使用舊的 jar
"$JDK/bin/jar" --create --file "$OUT/ownership-audit.new.jar" --manifest "$OUT/manifest.txt" -C "$OUT/classes" .

compile "$OUT/test-classes" "$OUT/classes;$JUNIT;$CP" $(find src/test/java -name '*.java')
printf '"%s"\n' "-cp" "${OUT//\\//}/classes;$OUT/test-classes;$JUNIT;${CP//\\//}" > "$OUT/test.args"
"$JDK/bin/java" -Xmx256m -Dstdout.encoding=UTF-8 "@$OUT/test.args" org.junit.platform.console.ConsoleLauncher execute --select-package lightcone.audit --details=summary --disable-banner
"$JDK/bin/java" -Xmx512m -Dstdout.encoding=UTF-8 "@$OUT/test.args" lightcone.audit.VerifyServer "$SERVER"

# agent 由系統類別載入器載入，不可以同時放在 classpath 上
printf '"%s"\n' "-javaagent:${OUT//\\//}/ownership-audit.new.jar" "-cp" "${OUT//\\//}/test-classes;${CP//\\//}" > "$OUT/agent.args"
(cd "$OUT" && "$JDK/bin/java" -Xmx512m -Dstdout.encoding=UTF-8 "@$OUT/agent.args" lightcone.audit.AgentCheck)

if [ "$1" = "--plugins" ]; then
  for name in faults play; do
    compile "$OUT/$name-classes" "$CP" $(find src/$name -name '*.java')
    cp src/$name/plugin.yml "$OUT/$name-classes/"
    "$JDK/bin/jar" --create --file "$OUT/audit-$name.jar" -C "$OUT/$name-classes" .
  done
fi
mv -f "$OUT/ownership-audit.new.jar" "$OUT/ownership-audit.jar"
echo "完成：$OUT/ownership-audit.jar"
