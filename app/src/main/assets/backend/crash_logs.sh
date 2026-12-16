#!/system/bin/sh
set -eu
PATH=/system/bin
export PATH
umask 077

fail() { printf 'ERROR %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" = 0 ] || fail '管理设备崩溃日志需要 Root 授权'
critical=/mnt/vendor/oplusreserve/media/log/criticalLog/persist/critical.log
vendor=/data/debugging/last_kmsg.txt
tool_root=/data/adb/sm8750-tuner

collect() {
    boot=$(cat /proc/sys/kernel/random/boot_id)
    uptime=$(cat /proc/uptime)
    cutoff=$(($(date +%s) - ${uptime%%.*} - 10))
    printf 'CRASH_BOOT %s\n' "$boot"

    boot_mode=$(getprop ro.boot.mode 2>/dev/null || true)
    [ -z "$boot_mode" ] || printf 'CRASH_BOOT_MODE %s\n' "$boot_mode"

    minidump_bin=/data/persist_log/DCS/minidump/minidump.bin
    if [ ! -L "$minidump_bin" ] && [ -f "$minidump_bin" ]; then
        md_mtime=$(stat -c %Y "$minidump_bin" 2>/dev/null || true)
        [ -z "$md_mtime" ] || printf 'CRASH_MINIDUMP_MTIME %s\n' "$md_mtime"
    fi

    if [ ! -L /proc/last_boot_reason ] && [ -f /proc/last_boot_reason ] && [ -r /proc/last_boot_reason ]; then
        printf 'BEGIN last_boot_reason\n'
        head -c 512 /proc/last_boot_reason 2>/dev/null || true
        printf '\nEND last_boot_reason\n'
    fi

    printf 'BEGIN reason\n'
    printf '%s\n%s\n' "$(getprop sys.boot.reason)" "$(getprop ro.boot.bootreason)"
    printf 'END reason\n'

    if [ ! -L /proc/shutdown_detect ] && [ -f /proc/shutdown_detect ] && [ -r /proc/shutdown_detect ]; then
        printf 'BEGIN shutdown_detect\n'
        head -c 2048 /proc/shutdown_detect 2>/dev/null || true
        printf '\nEND shutdown_detect\n'
    fi

    if [ ! -L "$critical" ] && [ -f "$critical" ] && [ -r "$critical" ]; then
        printf 'BEGIN critical\n'
        tail -c 524288 "$critical" | awk '
            /^<kernel-panic-begin>/ { capture=1 }
            capture { print }
            /^<kernel-panic-end>/ { capture=0 }
        '
        printf 'END critical\n'
    fi

    collected=0
    for p in /sys/fs/pstore/dmesg-ramoops* /sys/fs/pstore/console-ramoops* /proc/last_kmsg "$vendor"; do
        if [ "$collected" -ge 8 ]; then break; fi
        [ ! -L "$p" ] && [ -f "$p" ] && [ -r "$p" ] || continue
        digest=-
        if [ "$p" = "$vendor" ]; then
            modified=$(stat -c %Y "$p" 2>/dev/null) || continue
            [ "$modified" -ge "$cutoff" ] || continue
        fi
        if [ "$p" != /proc/last_kmsg ]; then
            sum=$(sha256sum "$p" 2>/dev/null) || continue
            digest=${sum%% *}
        fi
        printf 'BEGIN kernel:%s\nCRASH_HASH %s\n' "${p##*/}" "$digest"
        tail -c 98304 "$p" 2>/dev/null || true
        printf '\nEND kernel:%s\n' "${p##*/}"
        collected=$((collected + 1))
    done
}

delete_kernel() {
    [ "$#" = 2 ] || fail '内核日志参数无效'
    name=$1
    digest=$2
    case "$name" in
        dmesg-ramoops*|console-ramoops*)
            case "$name" in *[!a-zA-Z0-9_.-]*) fail '日志名称无效' ;; esac
            path=/sys/fs/pstore/$name
            ;;
        last_kmsg.txt) path=$vendor ;;
        *) fail '此日志源不支持删除' ;;
    esac
    case "$digest" in *[!a-f0-9]*) fail '日志校验值无效' ;; esac
    [ "${#digest}" = 64 ] || fail '日志校验值无效'
    [ ! -L "$path" ] || fail '日志路径已变更，请刷新后重试'
    [ -e "$path" ] || return 0
    sum=$(sha256sum "$path") || fail "无法校验 $name"
    [ "${sum%% *}" = "$digest" ] || return 0
    unlink "$path" || fail "系统拒绝删除 $name"
    [ ! -e "$path" ] || fail "无法确认 $name 已删除"
}

delete_critical() {
    case "$#" in
        0) ;;
        2)
            wanted_date=$1; wanted_marker=$2
            [ "${#wanted_date}" = 19 ] || fail '崩溃记录时间无效'
            case "$wanted_marker" in kernel_panic*) ;; *) fail '崩溃记录标记无效' ;; esac
            ;;
        *) fail '厂商日志参数无效' ;;
    esac
    [ ! -L "$critical" ] || fail '厂商日志路径已变更'
    [ -e "$critical" ] || return 0
    [ -f "$critical" ] || fail '厂商日志不是普通文件'

    if command -v lsof >/dev/null 2>&1; then
        holders=$(lsof -t "$critical" 2>/dev/null || true)
        others=$(printf '%s\n' "$holders" | awk -v self="$$" 'NF && $0 != self')
        [ -z "$others" ] || fail '厂商进程正在使用日志，请稍后重试'
    fi

    filter=
    trap '[ -z "$filter" ] || unlink "$filter" 2>/dev/null || true' EXIT
    trap 'exit 143' TERM HUP INT

    mkdir -p "$tool_root" || fail '无法准备 Root 日志工具目录'
    filter=$(mktemp "$tool_root/crash-log-filter.XXXXXX") || fail '无法准备日志过滤工具'
    cp "${0%/*}/crash_log_filter" "$filter" && chmod 700 "$filter" || fail '无法加载日志过滤工具'
    code=0
    "$filter" --replace "$critical" "$@" || code=$?
    case "$code" in
        0|3) return 0 ;;
        4) fail '厂商日志正在使用，请稍后重试' ;;
        5) fail '厂商日志正在更新，请刷新后重试' ;;
        6) fail '系统拒绝更新厂商日志' ;;
        *) fail '无法过滤厂商日志，原文件未修改' ;;
    esac
}

action=${1:-collect}
[ "$#" = 0 ] || shift
case "$action" in
    collect) [ "$#" = 0 ] || fail '日志参数无效'; collect ;;
    delete_critical) delete_critical "$@" ;;
    delete_kernel) delete_kernel "$@" ;;
    *) fail '日志操作无效' ;;
esac
