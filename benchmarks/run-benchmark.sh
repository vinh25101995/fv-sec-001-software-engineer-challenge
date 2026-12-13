#!/usr/bin/env bash
# macOS and Linux counterpart of run-benchmark.ps1, which needs Windows. Runs the aggregator
# several times and records the processing time it reports, the process wall time and the peak
# resident set size (RSS: memory pages the process actually touched, the counterpart of the
# Windows "peak working set"). Works with the bash 3.2 that ships with macOS.
#
# Usage, from the repository root after `mvn package`:
#   bash benchmarks/run-benchmark.sh [--java <java>] [--input <csv>] [--output <dir>] > benchmark.log
#
# Peak RSS comes from /usr/bin/time: the BSD time that ships with macOS, or GNU time on Linux
# (package "time" on Debian, Ubuntu, Fedora and Alpine). Without it, only times are recorded.
set -euo pipefail

java_cmd="java"
input="ad_data.csv"
output="results"
while [ $# -gt 0 ]; do
    case "$1" in
        --java)   java_cmd="${2:?missing value for --java}"; shift 2 ;;
        --input)  input="${2:?missing value for --input}"; shift 2 ;;
        --output) output="${2:?missing value for --output}"; shift 2 ;;
        *) echo "Unknown option: $1" >&2; exit 1 ;;
    esac
done

jar="target/ad-aggregator.jar"
[ -f "$jar" ] || { echo "$jar not found: run 'mvn package' first, from the repository root." >&2; exit 1; }
[ -f "$input" ] || { echo "Input file not found: $input" >&2; exit 1; }
# Options in the environment would apply to every scenario and blur the comparison.
unset JDK_JAVA_OPTIONS

# Which /usr/bin/time is available decides how peak RSS is read.
time_mode=none
if [ -x /usr/bin/time ]; then
    if gnu_probe=$(/usr/bin/time -f '%M' true 2>&1 >/dev/null) && [[ "$gnu_probe" =~ ^[0-9]+$ ]]; then
        time_mode=gnu
    elif /usr/bin/time -l true >/dev/null 2>&1; then
        time_mode=bsd
    fi
fi

os=$(uname -s)
if [ "$os" = "Darwin" ]; then
    cpu=$(sysctl -n machdep.cpu.brand_string 2>/dev/null || echo "unknown CPU")
    cpus=$(sysctl -n hw.logicalcpu 2>/dev/null || echo "?")
    ram_bytes=$(sysctl -n hw.memsize 2>/dev/null || echo 0)
else
    cpu=$(awk -F': ' '/^model name/ { print $2; exit }' /proc/cpuinfo 2>/dev/null || true)
    [ -n "$cpu" ] || cpu="unknown CPU"
    cpus=$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo "?")
    ram_bytes=$(awk '/^MemTotal:/ { print $2 * 1024; exit }' /proc/meminfo 2>/dev/null || echo 0)
fi
ram_gb=$(awk -v b="$ram_bytes" 'BEGIN { printf "%.1f", b / 1073741824 }')

# The numbers describe this commit only; "-dirty" means uncommitted changes were measured.
# Changes under benchmarks/, such as this log being written, are not counted.
commit="unknown"
if command -v git >/dev/null 2>&1 && git rev-parse --short HEAD >/dev/null 2>&1; then
    commit=$(git rev-parse --short HEAD)
    if ! git diff --quiet HEAD -- . ':(exclude)benchmarks'; then
        commit="$commit-dirty"
    fi
fi

case "$time_mode" in
    gnu)  memory_source="peak RSS from GNU time" ;;
    bsd)  memory_source="peak RSS from BSD time" ;;
    none) memory_source="not measured (install GNU time, package 'time')" ;;
esac

echo "Date: $(date '+%Y-%m-%d %H:%M')"
echo "Commit: $commit"
echo "Machine: $cpu, $cpus logical CPUs, $ram_gb GB RAM, $os $(uname -r)"
echo "Java: $("$java_cmd" -version 2>&1 | awk 'NR == 1')"
echo "Input: $input ($(wc -c < "$input" | tr -d ' ') bytes)"
echo "Memory: $memory_source"
echo

out_file=$(mktemp "${TMPDIR:-/tmp}/adagg-bench.XXXXXX")
err_file=$(mktemp "${TMPDIR:-/tmp}/adagg-bench.XXXXXX")
time_file=$(mktemp "${TMPDIR:-/tmp}/adagg-bench.XXXXXX")
trap 'rm -f "$out_file" "$err_file" "$time_file"' EXIT

recommended="-Xmx16m -XX:+UseSerialGC"
# label | JVM options | program options. Options are split on spaces, so none may contain one.
scenarios="recommended (-Xmx16m -XX:+UseSerialGC), all cores|$recommended|
recommended (-Xmx16m -XX:+UseSerialGC), all cores|$recommended|
recommended (-Xmx16m -XX:+UseSerialGC), all cores|$recommended|
-Xmx16m with default G1, all cores|-Xmx16m|
-Xmx16m with default G1, all cores|-Xmx16m|
JVM defaults, all cores||
JVM defaults, all cores||
recommended, 4 threads|$recommended|--threads 4
recommended, 1 thread|$recommended|--threads 1"

while IFS='|' read -r label jvm_options program_options <&3; do
    : > "$time_file"
    set +e
    # $jvm_options and $program_options are unquoted on purpose: each holds several arguments.
    case "$time_mode" in
        gnu)
            /usr/bin/time -o "$time_file" -f '%e %M' "$java_cmd" $jvm_options -jar "$jar" \
                --input "$input" --output "$output" $program_options < /dev/null > "$out_file" 2> "$err_file"
            status=$? ;;
        bsd)
            # BSD time writes its report to stderr, together with the program's own stderr.
            /usr/bin/time -l "$java_cmd" $jvm_options -jar "$jar" \
                --input "$input" --output "$output" $program_options < /dev/null > "$out_file" 2> "$time_file"
            status=$?
            grep -v -E '^[[:space:]]*[0-9.]+[[:space:]]+[a-z]' "$time_file" > "$err_file" ;;
        none)
            TIMEFORMAT='%R'
            { time "$java_cmd" $jvm_options -jar "$jar" \
                --input "$input" --output "$output" $program_options < /dev/null > "$out_file" 2> "$err_file"; } 2> "$time_file"
            status=$? ;;
    esac
    set -e

    case "$time_mode" in
        gnu)
            wall=$(awk 'END { printf "%.2f", $1 }' "$time_file")
            rss=$(awk 'END { printf "%.1f MB", $2 / 1024 }' "$time_file") ;;
        bsd)
            wall=$(awk '$2 == "real" { printf "%.2f", $1; exit }' "$time_file")
            rss=$(awk '/maximum resident set size/ { printf "%.1f MB", $1 / 1048576; exit }' "$time_file") ;;
        none)
            wall=$(awk 'END { printf "%.2f", $1 }' "$time_file")
            rss="n/a" ;;
    esac

    echo "[$label] exit=$status, process wall time=$wall s, peak RSS=$rss"
    sed 's/^/    /' "$out_file"
    if [ "$status" -ne 0 ]; then
        sed 's/^/    stderr: /' "$err_file"
    fi
done 3<<EOF
$scenarios
EOF
