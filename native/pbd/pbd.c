/*
 * pbd - PicoBox root daemon for PICO Space Pro (B3110 / swan)
 *
 * The CVE-2026-99491 exploit gives one process uid=0 with the full capability
 * set inside the shell SELinux domain, and that state dies with the process.
 * pbd is started *by the exploit* as that process' final exec target, forks
 * itself into the background (setsid) and keeps serving root commands over a
 * local UNIX socket for the rest of the boot session.
 *
 * Protocol (all integers little-endian):
 *
 *   client -> daemon : u32 cmd_len, then cmd_len bytes of command text
 *   daemon -> client : { u32 frame_len, frame_len bytes }* , u32 0, u32 status
 *
 * The daemon executes the command through /system/bin/sh -c, streaming merged
 * stdout/stderr back in frames (<= 8192 bytes each), then the exit status.
 * Clients are only accepted from uid 0 (root) or uid 2000 (shell); the socket
 * is created 0666 so the shell-owned client can connect from a Shizuku user
 * service, but every connection is checked with SO_PEERCRED.
 *
 * Usage:
 *   pbd serve [--foreground] <socket>   start daemon (auto-backgrounds)
 *   pbd ping <socket>                   print daemon status
 *   pbd exec <socket> <cmd> [args...]   run command through the daemon
 *   pbd stop <socket>                   ask the daemon to exit
 *
 * Built for aarch64 Android with the NDK; no libc++ dependency (-static).
 */

#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <stddef.h>
#include <time.h>
#include <unistd.h>

#define PBD_VERSION "pbd/1.0"

#define MAX_CMD       (1024 * 1024)
#define FRAME_MAX     8192
#define DEFAULT_TMOUT 300
#define PING_CMD      "__PBD_PING__"
#define STOP_CMD      "__PBD_STOP__"

static int g_verbose = 0;

static void logmsg(const char *fmt, ...)
{
    va_list ap;
    if (!g_verbose)
        return;
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    fputc('\n', stderr);
    fflush(stderr);
}

/* ---- small helpers ---------------------------------------------------- */

static int write_all(int fd, const void *buf, size_t len)
{
    const uint8_t *p = buf;
    while (len > 0) {
        ssize_t n = write(fd, p, len);
        if (n < 0) {
            if (errno == EINTR)
                continue;
            return -1;
        }
        p += n;
        len -= (size_t)n;
    }
    return 0;
}

static int read_all(int fd, void *buf, size_t len)
{
    uint8_t *p = buf;
    while (len > 0) {
        ssize_t n = read(fd, p, len);
        if (n < 0) {
            if (errno == EINTR)
                continue;
            return -1;
        }
        if (n == 0)
            return -1;
        p += n;
        len -= (size_t)n;
    }
    return 0;
}

static int write_u32(int fd, uint32_t v)
{
    return write_all(fd, &v, 4);
}

static int read_u32(int fd, uint32_t *v)
{
    return read_all(fd, v, 4);
}

static double now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec * 1000.0 + (double)ts.tv_nsec / 1e6;
}

/* Fill a sockaddr_un.  A path starting with '@' selects the abstract
 * namespace (Linux), which avoids filesystem/SELinux path restrictions inside
 * /data/local/tmp. */
static socklen_t fill_addr(struct sockaddr_un *addr, const char *path)
{
    size_t len;

    memset(addr, 0, sizeof(*addr));
    addr->sun_family = AF_UNIX;
    len = strlen(path);
    if (path[0] == '@') {
        if (len >= sizeof(addr->sun_path)) { /* +1 because of leading NUL */
            errno = ENAMETOOLONG;
            return 0;
        }
        memcpy(addr->sun_path + 1, path + 1, len - 1);
        return (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + len - 1);
    }
    if (len >= sizeof(addr->sun_path)) {
        errno = ENAMETOOLONG;
        return 0;
    }
    memcpy(addr->sun_path, path, len);
    return (socklen_t)(offsetof(struct sockaddr_un, sun_path) + len + 1);
}

static int connect_daemon(const char *path)
{
    struct sockaddr_un addr;
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0)
        return -1;
    if (fill_addr(&addr, path) == 0) {
        close(fd);
        return -1;
    }
    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        int e = errno;
        close(fd);
        errno = e;
        return -1;
    }
    return fd;
}

/* Join argv[start..] with single spaces; caller frees. */
static char *join_argv(int argc, char **argv, int start)
{
    size_t len = 1;
    char *out;
    int i;

    for (i = start; i < argc; i++)
        len += strlen(argv[i]) + 1;
    out = malloc(len);
    if (!out)
        return NULL;
    out[0] = 0;
    for (i = start; i < argc; i++) {
        if (i > start)
            strcat(out, " ");
        strcat(out, argv[i]);
    }
    return out;
}

/* ---- client side ------------------------------------------------------ */

static int client_run(const char *sock, const char *cmd, int quiet)
{
    uint32_t len = (uint32_t)strlen(cmd);
    uint32_t status = 0;
    int fd = connect_daemon(sock);

    if (fd < 0) {
        fprintf(stderr, "pbd: cannot connect %s: %s\n", sock, strerror(errno));
        return 127;
    }
    if (write_u32(fd, len) != 0 || write_all(fd, cmd, len) != 0) {
        fprintf(stderr, "pbd: write request failed: %s\n", strerror(errno));
        close(fd);
        return 127;
    }
    for (;;) {
        uint32_t flen;
        char buf[FRAME_MAX];
        if (read_u32(fd, &flen) != 0) {
            fprintf(stderr, "pbd: daemon closed the connection\n");
            close(fd);
            return 127;
        }
        if (flen == 0)
            break;
        if (flen > FRAME_MAX) {
            fprintf(stderr, "pbd: bad frame length %u\n", flen);
            close(fd);
            return 127;
        }
        {
            uint32_t got = 0;
            while (got < flen) {
                ssize_t n = read(fd, buf + got, flen - got);
                if (n <= 0) {
                    fprintf(stderr, "pbd: short frame\n");
                    close(fd);
                    return 127;
                }
                got += (uint32_t)n;
            }
        }
        if (!quiet && write_all(STDOUT_FILENO, buf, flen) != 0) {
            /* stdout gone; keep draining so the daemon can finish */
        }
    }
    if (read_u32(fd, &status) != 0) {
        close(fd);
        return 127;
    }
    close(fd);
    return (int)status;
}

static int client_ping(const char *sock)
{
    int rc = client_run(sock, PING_CMD, 0);
    return rc;
}

/* ---- daemon side ------------------------------------------------------ */

static int run_command(int cfd, const char *cmd)
{
    int pipefd[2];
    pid_t pid;
    uint32_t status = 0;
    double deadline;
    int kill_timer = 0;

    if (pipe(pipefd) != 0) {
        write_u32(cfd, 0);
        write_u32(cfd, 125);
        return -1;
    }
    pid = fork();
    if (pid < 0) {
        close(pipefd[0]);
        close(pipefd[1]);
        write_u32(cfd, 0);
        write_u32(cfd, 125);
        return -1;
    }
    if (pid == 0) {
        /* child: stdin from /dev/null, stdout+stderr into the pipe */
        int devnull = open("/dev/null", O_RDONLY);
        dup2(devnull >= 0 ? devnull : 0, STDIN_FILENO);
        dup2(pipefd[1], STDOUT_FILENO);
        dup2(pipefd[1], STDERR_FILENO);
        close(pipefd[0]);
        close(pipefd[1]);
        execl("/system/bin/sh", "sh", "-c", cmd, (char *)NULL);
        _exit(127);
    }
    close(pipefd[1]);
    deadline = now_ms() + (double)DEFAULT_TMOUT * 1000.0;

    for (;;) {
        char buf[FRAME_MAX];
        ssize_t n = read(pipefd[0], buf, sizeof(buf));
        if (n > 0) {
            if (write_u32(cfd, (uint32_t)n) != 0 ||
                write_all(cfd, buf, (size_t)n) != 0) {
                /* client vanished: kill the child and bail out */
                kill(pid, SIGKILL);
                close(pipefd[0]);
                waitpid(pid, NULL, 0);
                return -1;
            }
            continue;
        }
        if (n < 0 && errno == EINTR)
            continue;
        break; /* EOF or error */
    }
    close(pipefd[0]);

    /* wait for the child, enforcing the per-command timeout */
    for (;;) {
        int wstatus = 0;
        pid_t r = waitpid(pid, &wstatus, WNOHANG);
        if (r == pid) {
            if (WIFEXITED(wstatus))
                status = (uint32_t)WEXITSTATUS(wstatus);
            else if (WIFSIGNALED(wstatus))
                status = 128u + (uint32_t)WTERMSIG(wstatus);
            break;
        }
        if (r < 0) {
            status = 125;
            break;
        }
        if (now_ms() > deadline && !kill_timer) {
            kill(pid, SIGTERM);
            kill_timer = 1;
        }
        usleep(20000);
    }
    write_u32(cfd, 0);
    write_u32(cfd, status);
    return 0;
}

static int peer_allowed(int cfd)
{
    struct ucred cred;
    socklen_t len = sizeof(cred);
    if (getsockopt(cfd, SOL_SOCKET, SO_PEERCRED, &cred, &len) != 0)
        return 0;
    return cred.uid == 0 || cred.uid == 2000;
}

static void daemon_cleanup(const char *sock)
{
    char pidpath[512];
    if (sock[0] == '@')
        return;
    snprintf(pidpath, sizeof(pidpath), "%s.pid", sock);
    unlink(pidpath);
    unlink(sock);
}

static int daemon_loop(const char *sock)
{
    struct sockaddr_un addr;
    char pidpath[512];
    int lfd;
    FILE *pf;
    mode_t old_umask;

    if (sock[0] != '@')
        unlink(sock);
    lfd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (lfd < 0) {
        fprintf(stderr, "pbd: socket: %s\n", strerror(errno));
        return 1;
    }
    if (fill_addr(&addr, sock) == 0) {
        fprintf(stderr, "pbd: socket path too long\n");
        return 1;
    }
    if (bind(lfd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        fprintf(stderr, "pbd: bind %s: %s\n", sock, strerror(errno));
        return 1;
    }
    if (sock[0] != '@') {
        old_umask = umask(0);
        chmod(sock, 0666);
        umask(old_umask);
    }
    if (listen(lfd, 8) != 0) {
        fprintf(stderr, "pbd: listen: %s\n", strerror(errno));
        return 1;
    }

    if (sock[0] != '@') {
        snprintf(pidpath, sizeof(pidpath), "%s.pid", sock);
        pf = fopen(pidpath, "w");
        if (pf) {
            fprintf(pf, "%d\n", (int)getpid());
            fclose(pf);
        }
    }
    logmsg("[pbd] listening on %s uid=%d pid=%d", sock, (int)getuid(),
           (int)getpid());

    for (;;) {
        int cfd = accept(lfd, NULL, NULL);
        uint32_t len = 0;
        char *cmd = NULL;
        if (cfd < 0) {
            if (errno == EINTR)
                continue;
            break;
        }
        if (!peer_allowed(cfd)) {
            struct ucred cred;
            socklen_t clen = sizeof(cred);
            int uid = -1;
            if (getsockopt(cfd, SOL_SOCKET, SO_PEERCRED, &cred, &clen) == 0)
                uid = (int)cred.uid;
            logmsg("[pbd] reject peer uid=%d", uid);
            close(cfd);
            continue;
        }
        if (read_u32(cfd, &len) != 0 || len == 0 || len > MAX_CMD) {
            close(cfd);
            continue;
        }
        cmd = malloc((size_t)len + 1);
        if (!cmd) {
            close(cfd);
            continue;
        }
        if (read_all(cfd, cmd, len) != 0) {
            free(cmd);
            close(cfd);
            continue;
        }
        cmd[len] = 0;

        if (strcmp(cmd, PING_CMD) == 0) {
            char out[160];
            snprintf(out, sizeof(out), "PONG %s uid=%d pid=%d", PBD_VERSION,
                     (int)getuid(), (int)getpid());
            write_u32(cfd, (uint32_t)strlen(out));
            write_all(cfd, out, strlen(out));
            write_u32(cfd, 0);
            write_u32(cfd, 0);
        } else if (strcmp(cmd, STOP_CMD) == 0) {
            const char *bye = "STOPPING";
            write_u32(cfd, (uint32_t)strlen(bye));
            write_all(cfd, bye, strlen(bye));
            write_u32(cfd, 0);
            write_u32(cfd, 0);
            free(cmd);
            close(cfd);
            close(lfd);
            daemon_cleanup(sock);
            logmsg("[pbd] stopped");
            return 0;
        } else {
            logmsg("[pbd] exec: %s", cmd);
            run_command(cfd, cmd);
        }
        free(cmd);
        close(cfd);
    }
    close(lfd);
    daemon_cleanup(sock);
    return 0;
}

static int daemonize(const char *sock, int foreground)
{
    pid_t pid;
    int fd;

    if (foreground)
        return daemon_loop(sock);

    pid = fork();
    if (pid < 0) {
        fprintf(stderr, "pbd: fork: %s\n", strerror(errno));
        return 1;
    }
    if (pid > 0)
        return 0; /* parent exits, exploit process ends cleanly */

    if (setsid() < 0) {
        /* not fatal */
    }
    pid = fork();
    if (pid < 0)
        _exit(1);
    if (pid > 0)
        _exit(0);

    chdir("/");
    fd = open("/dev/null", O_RDWR);
    if (fd >= 0) {
        dup2(fd, STDIN_FILENO);
        dup2(fd, STDOUT_FILENO);
        dup2(fd, STDERR_FILENO);
        if (fd > 2)
            close(fd);
    }
    signal(SIGPIPE, SIG_IGN);
    signal(SIGHUP, SIG_IGN);
    umask(022);
    return daemon_loop(sock);
}

int main(int argc, char **argv)
{
    if (argc < 3) {
        fprintf(stderr,
                "pbd " PBD_VERSION " - PicoBox root daemon\n"
                "usage: pbd serve [--foreground] <socket>\n"
                "       pbd ping <socket>\n"
                "       pbd exec <socket> <command> [args...]\n"
                "       pbd stop <socket>\n");
        return 2;
    }

    if (strcmp(argv[1], "serve") == 0) {
        int foreground = 0;
        const char *sock;
        int i;
        for (i = 2; i < argc - 1; i++) {
            if (strcmp(argv[i], "--foreground") == 0)
                foreground = 1;
            else if (strcmp(argv[i], "--verbose") == 0)
                g_verbose = 1;
            else {
                fprintf(stderr, "pbd: unknown option %s\n", argv[i]);
                return 2;
            }
        }
        sock = argv[argc - 1];
        return daemonize(sock, foreground);
    }

    if (strcmp(argv[1], "ping") == 0)
        return client_ping(argv[2]);

    if (strcmp(argv[1], "stop") == 0)
        return client_run(argv[2], STOP_CMD, 0);

    if (strcmp(argv[1], "exec") == 0) {
        char *cmd;
        int rc;
        if (argc < 4) {
            fprintf(stderr, "pbd: exec needs a command\n");
            return 2;
        }
        cmd = join_argv(argc, argv, 3);
        if (!cmd)
            return 2;
        rc = client_run(argv[2], cmd, 0);
        free(cmd);
        return rc;
    }

    fprintf(stderr, "pbd: unknown command %s\n", argv[1]);
    return 2;
}
