/*
 * Starts the bundled ffmpeg with the source video already open on descriptor 3. Java's
 * ProcessBuilder cannot hand an arbitrary descriptor to a child, and a content:// video cannot be
 * reopened by path, so the fork happens here.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <unistd.h>

static void close_from(int first) {
    long limit = sysconf(_SC_OPEN_MAX);
    if (limit < 0 || limit > 4096) limit = 4096;
    for (int fd = first; fd < limit; fd++) close(fd);
}

/* Returns {pid, stdout descriptor, stderr descriptor}. */
JNIEXPORT jintArray JNICALL
Java_org_lecturecompressor_NativeProcess_spawn(JNIEnv *env, jclass type, jobjectArray arguments,
                                               jint source) {
    (void) type;
    int count = (*env)->GetArrayLength(env, arguments);
    char **argv = calloc((size_t) count + 1, sizeof(char *));
    if (!argv) return NULL;
    for (int i = 0; i < count; i++) {
        jstring value = (*env)->GetObjectArrayElement(env, arguments, i);
        const char *chars = (*env)->GetStringUTFChars(env, value, NULL);
        argv[i] = chars ? strdup(chars) : NULL;
        if (chars) (*env)->ReleaseStringUTFChars(env, value, chars);
        (*env)->DeleteLocalRef(env, value);
    }
    int out[2] = {-1, -1};
    int err[2] = {-1, -1};
    pid_t pid = -1;
    if (pipe2(out, O_CLOEXEC) == 0 && pipe2(err, O_CLOEXEC) == 0) {
        pid = fork();
    }
    if (pid == 0) {
        /* Only async-signal-safe calls from here on. */
        prctl(PR_SET_PDEATHSIG, SIGKILL);
        int null = open("/dev/null", O_RDONLY);
        if (null >= 0) dup2(null, 0);
        /* Move the descriptors out of the way before placing them on 1, 2 and 3. */
        int o = fcntl(out[1], F_DUPFD, 10);
        int e = fcntl(err[1], F_DUPFD, 10);
        int s = source >= 0 ? fcntl(source, F_DUPFD, 10) : -1;
        dup2(o, 1);
        dup2(e, 2);
        if (s >= 0) dup2(s, 3);
        close_from(s >= 0 ? 4 : 3);
        setpriority(PRIO_PROCESS, 0, 4);
        execv(argv[0], argv);
        _exit(127);
    }
    for (int i = 0; i < count; i++) free(argv[i]);
    free(argv);
    if (out[1] >= 0) close(out[1]);
    if (err[1] >= 0) close(err[1]);
    if (pid < 0) {
        if (out[0] >= 0) close(out[0]);
        if (err[0] >= 0) close(err[0]);
        return NULL;
    }
    jintArray result = (*env)->NewIntArray(env, 3);
    if (result) {
        jint values[3] = {pid, out[0], err[0]};
        (*env)->SetIntArrayRegion(env, result, 0, 3, values);
    }
    return result;
}

/* Blocks until the child ends: its exit code, or 128 plus the signal that ended it. */
JNIEXPORT jint JNICALL
Java_org_lecturecompressor_NativeProcess_waitFor(JNIEnv *env, jclass type, jint pid) {
    (void) env;
    (void) type;
    int status = 0;
    while (waitpid(pid, &status, 0) < 0) {
        if (errno != EINTR) return -1;
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}
