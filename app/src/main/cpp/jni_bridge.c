#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <stdlib.h>
#include <pthread.h>

#define TAG "T2S_JNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/* dari Go c-archive */
extern int tun2socks_main(int argc, char **argv);

typedef struct {
    int fd;
    char *proxy;
} run_args_t;

static pthread_t g_thread;
static int g_running = 0;
static volatile int g_stop = 0;

static void *run_thread(void *p) {
    run_args_t *a = (run_args_t *)p;
    char fd_arg[32];
    snprintf(fd_arg, sizeof(fd_arg), "fd://%d", a->fd);

    char *argv[] = {
        "tun2socks",
        "-device", fd_arg,
        "-proxy", a->proxy,
        "-loglevel", "info",
        NULL
    };
    int argc = 7;
    LOGI("starting tun2socks: device=%s proxy=%s", fd_arg, a->proxy);
    int rc = tun2socks_main(argc, argv);
    LOGI("tun2socks exited rc=%d", rc);
    free(a->proxy);
    free(a);
    g_running = 0;
    return NULL;
}

JNIEXPORT jint JNICALL
Java_com_zyxproxy_app_Tun2SocksNative_run(JNIEnv *env, jclass clazz,
                                          jint fd, jstring proxy) {
    if (g_running) { LOGE("already running"); return -1; }
    const char *c_proxy = (*env)->GetStringUTFChars(env, proxy, NULL);
    run_args_t *a = malloc(sizeof(run_args_t));
    a->fd = fd;
    a->proxy = strdup(c_proxy);
    (*env)->ReleaseStringUTFChars(env, proxy, c_proxy);
    g_running = 1;
    g_stop = 0;
    if (pthread_create(&g_thread, NULL, run_thread, a) != 0) {
        LOGE("pthread_create failed");
        g_running = 0;
        return -2;
    }
    pthread_detach(g_thread);
    return 0;
}

JNIEXPORT void JNICALL
Java_com_zyxproxy_app_Tun2SocksNative_stop(JNIEnv *env, jclass clazz) {
    g_stop = 1;
    /* tun2socks_main tidak punya API stop; close fd dari luar akan bikin read error dan keluar */
    /* di sini kita cukup flag; PFD close di Kotlin memicu exit */
    LOGI("stop requested");
}
