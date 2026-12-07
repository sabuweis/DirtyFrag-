#include <dirent.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#define BLKROSET   0x125d
#ifndef DF_MANAGER_PACKAGE
#define DF_MANAGER_PACKAGE "com.li.CoreSU"
#endif

#define KSUD_STAGE "/data/user_de/0/" DF_MANAGER_PACKAGE "/ksud"
#define KSUD       "/data/adb/ksud"
#define PREFS_PATH "/data/user_de/0/" DF_MANAGER_PACKAGE "/shared_prefs/dfroot.xml"
#define MODULES_DIR "/data/adb/modules"

static int pref_true(const char *buf, const char *key)
{
    char needle[64];
    snprintf(needle, sizeof(needle), "name=\"%s\"", key);
    char *p = strstr(buf, needle);
    if (!p) return 0;
    char *tag_end = strchr(p, '>');
    char *v = strstr(p, "value=\"true\"");
    return v && tag_end && v < tag_end;
}

static int read_prefs(char *su_manager, size_t su_manager_size, int *soft_reboot,
                      int *disable_modules)
{
    int fd = open(PREFS_PATH, O_RDONLY);
    if (fd < 0) return -1;

    char buf[4096];
    int n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return -1;
    buf[n] = '\0';

    char *p = strstr(buf, "name=\"su_manager\">");
    if (!p) return -1;
    p += strlen("name=\"su_manager\">");
    char *end = strchr(p, '<');
    if (!end) return -1;
    size_t len = end - p;
    if (len == 0 || len >= su_manager_size) return -1;
    memcpy(su_manager, p, len);
    su_manager[len] = '\0';

    *soft_reboot = pref_true(buf, "soft_reboot");
    *disable_modules = pref_true(buf, "disable_modules");

    return 0;
}

static int adopt_zygote_env(void)
{
    FILE *f = popen("pidof zygote64 zygote", "r");
    if (!f) return -1;
    int pid = 0;
    fscanf(f, "%d", &pid);
    pclose(f);
    if (!pid) return -1;

    char path[32];
    snprintf(path, sizeof(path), "/proc/%d/environ", pid);
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    static char buf[16384];
    int n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return -1;
    buf[n] = '\0';
    for (char *p = buf, *end = buf + n; p < end; p += strlen(p) + 1)
        putenv(p);
    return 0;
}

static int should_ro(const char *name)
{
    size_t len = strlen(name);
    if (!strcmp(name, "super"))  return 1;
    if (!strcmp(name, "misc"))   return 1;
    if (!strcmp(name, "steady")) return 1;
    if (len >= 2 && name[len - 2] == '_' &&
        (name[len - 1] == 'a' || name[len - 1] == 'b'))
        return 1;
    return 0;
}

static int set_partitions_ro(void)
{
    DIR *dir = opendir("/dev/block/by-name");
    if (!dir)
        return -1;

    struct dirent *ent;
    while ((ent = readdir(dir))) {
        if (!should_ro(ent->d_name))
            continue;

        char path[128];
        snprintf(path, sizeof(path), "/dev/block/by-name/%s", ent->d_name);

        int fd = open(path, O_RDONLY);
        if (fd < 0)
            continue;

        struct stat st;
        if (fstat(fd, &st) == 0 && S_ISBLK(st.st_mode)) {
            int on = 1;
            ioctl(fd, BLKROSET, &on);
        }
        close(fd);
    }

    closedir(dir);
    return 0;
}

static int late_load_running(void)
{
    DIR *d = opendir("/proc");
    if (!d)
        return 0;
    struct dirent *e;
    char path[64], buf[256];
    int found = 0;
    while ((e = readdir(d)) != NULL) {
        char *end;
        strtol(e->d_name, &end, 10);
        if (*end) continue;
        snprintf(path, sizeof(path), "/proc/%s/cmdline", e->d_name);
        int fd = open(path, O_RDONLY | O_CLOEXEC);
        if (fd < 0) continue;
        int n = read(fd, buf, sizeof(buf) - 1);
        close(fd);
        if (n <= 0) continue;
        buf[n] = '\0';
        for (int i = 0; i < n; i++)
            if (!buf[i]) buf[i] = ' ';
        if (strstr(buf, "ksud") && strstr(buf, "late-load")) {
            found = 1;
            break;
        }
    }
    closedir(d);
    return found;
}

static int run_ctx(const char *ctx, char *const argv[])
{
    pid_t pid = fork();
    if (pid < 0)
        return -1;
    if (pid == 0) {
        if (ctx) {
            int fd = open("/proc/self/attr/exec", O_WRONLY);
            if (fd >= 0) { write(fd, ctx, strlen(ctx)); close(fd); }
        }
        execv(argv[0], argv);
        _exit(127);
    }
    int status;
    waitpid(pid, &status, 0);
    return WIFEXITED(status) ? WEXITSTATUS(status) : -1;
}

static void touch(const char *path)
{
    int fd = open(path, O_CREAT | O_WRONLY, 0666);
    if (fd >= 0)
        close(fd);
}

/* Mark every installed module disabled before ksud runs. A broken module
 * otherwise loads on the next boot and bootloops the device. */
static int disable_modules(void)
{
    DIR *dir = opendir(MODULES_DIR);
    if (!dir)
        return -1;

    struct dirent *ent;
    while ((ent = readdir(dir))) {
        if (ent->d_name[0] == '.')
            continue;
        char path[256];
        snprintf(path, sizeof(path), MODULES_DIR "/%s/disable", ent->d_name);
        touch(path);
    }
    closedir(dir);
    return 0;
}

int main(void)
{
    /* stdout is a pipe (the app reads it line by line), so the default
     * fully-buffered mode would drop every message that matters the moment the
     * process is killed. Unbuffer it, and ignore SIGPIPE: a closed pipe means
     * the parent is already gone, and dying on the first write would hide the
     * real failure instead of reporting it. */
    setvbuf(stdout, NULL, _IONBF, 0);
    signal(SIGPIPE, SIG_IGN);

    printf("bootstrap: entered main\n");
    touch("/dev/dfm1");

    char su_manager[256];
    int soft_reboot, disable_mods;
    printf("bootstrap: loading app preferences file\n");
    if (read_prefs(su_manager, sizeof(su_manager), &soft_reboot, &disable_mods) != 0) {
        printf("bootstrap: ERROR - reading prefs failed\n");
        touch("/dev/dfme0");
        return 1;
    }
    printf("bootstrap: prefs ok manager=%s soft_reboot=%d disable_mods=%d\n",
           su_manager, soft_reboot, disable_mods);
    touch("/dev/dfm2");

    printf("bootstrap: cloning zygote env\n");
    if (adopt_zygote_env())
        printf("bootstrap: WARNING - clone zygote env failed\n");
    touch("/dev/dfm3");

    printf("bootstrap: setting partitions ro\n");
    if (set_partitions_ro())
        printf("bootstrap: WARNING - set partitions ro failed\n");

    if (disable_mods) {
        printf("bootstrap: disabling ksu modules\n");
        touch("/dev/dfm4");
        if (disable_modules()) {
            printf("bootstrap: ERROR - disable modules failed\n");
            touch("/dev/dfme1");
            return 1;
        }
    }
    touch("/dev/dfm5");

    // ksu only allows init to switch to ksud context and we are in kernel
    // context now; once ksu starts selinux is enforcing, but here it is still
    // permissive, so switch our context while we still can.
    printf("bootstrap: forking for context switch\n");
    pid_t pid = fork();
    if (pid < 0) {
        printf("bootstrap: ERROR - fork failed\n");
        return 1;
    }
    if (pid == 0) {
        int ctxfd = open("/proc/self/attr/current", O_WRONLY);
        if (ctxfd >= 0) {
            const char *ctx = "u:r:init:s0";
            ssize_t w = write(ctxfd, ctx, strlen(ctx));
            close(ctxfd);
            printf("bootstrap: attr/current write=%zd\n", w);
        } else {
            printf("bootstrap: WARNING - cannot open attr/current\n");
        }
        printf("bootstrap: exec %s late-load --package-name %s\n",
               KSUD_STAGE, su_manager);
        int rc = run_ctx(NULL, (char *[]){ KSUD_STAGE, "late-load", "--package-name", su_manager, NULL });
        printf("bootstrap: ksud returned %d\n", rc);
        if (rc == 0) {
            printf("bootstrap: SUCCESS - ksud late-load ok\n");
            touch("/dev/dfm6");
            if (soft_reboot) {
                printf("bootstrap: waiting for late-load to finish\n");
                while (late_load_running()) sleep(1);
                printf("bootstrap: issuing soft-reboot\n");
                run_ctx("u:r:ksu:s0", (char *[]){ KSUD, "soft-reboot", NULL });
            }
        } else {
            printf("bootstrap: ERROR - ksud nonzero exit %d\n", rc);
            touch("/dev/dfme2");
        }
        printf("bootstrap: child exiting\n");
        _exit(0);
    }
    int status;
    waitpid(pid, &status, 0);
    printf("bootstrap: child done status=%d\n", status);

    // Deliberately kept, unlike upstream 1.16: the modules we ship are the 1.11
    // builds, which do not unregister themselves. Dropping this would leave
    // dfroot resident in the kernel with no way to remove it short of a reboot.
    printf("bootstrap: unloading dfroot\n");
    run_ctx(NULL, (char *[]){ "/system/bin/rmmod", "dfroot", NULL });
    printf("bootstrap: done\n");
    return 0;
}
