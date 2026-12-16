#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <stdlib.h>
#include <pthread.h>
#include "hev-socks5-tunnel.h"

#define TAG "HevJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static pthread_t g_thread;
static volatile int g_running = 0;
static int g_tun_fd = -1;

static void *run_thread(void *arg) {
    int fd = *(int*)arg;
    LOGI("hev init fd=%d", fd);
    if (hev_socks5_tunnel_init(fd) != 0) {
        LOGE("hev init fail");
        g_running = 0;
        return NULL;
    }
    LOGI("hev run");
    int rc = hev_socks5_tunnel_run();
    LOGI("hev run exit rc=%d", rc);
    g_running = 0;
    return NULL;
}

JNIEXPORT jint JNICALL
Java_com_zyxproxy_app_HevBridge_nativeRun(JNIEnv *env, jclass clazz,
                                          jint tunFd, jstring configPath) {
    if (g_running) { LOGE("already running"); return -1; }
    const char *path = (*env)->GetStringUTFChars(env, configPath, NULL);
    LOGI("config: %s", path);

    if (hev_socks5_tunnel_init(tunFd) != 0) {
        LOGE("init fail");
        (*env)->ReleaseStringUTFChars(env, configPath, path);
        return -2;
    }
    (*env)->ReleaseStringUTFChars(env, configPath, path);

    g_tun_fd = tunFd;
    g_running = 1;
    if (pthread_create(&g_thread, NULL, run_thread, &g_tun_fd) != 0) {
        LOGE("pthread_create fail");
        hev_socks5_tunnel_fini();
        g_running = 0;
        return -3;
    }
    pthread_detach(g_thread);
    return 0;
}

JNIEXPORT void JNICALL
Java_com_zyxproxy_app_HevBridge_nativeStop(JNIEnv *env, jclass clazz) {
    LOGI("stop requested");
    if (g_running) {
        hev_socks5_tunnel_stop();
    }
    g_running = 0;
}
