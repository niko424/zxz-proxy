#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>
#include "hev-socks5-tunnel.h"

#define TAG "HevJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static hev_ctx_t *g_ctx = NULL;
static int g_tun_fd = -1;

JNIEXPORT void JNICALL
Java_com_zyxproxy_app_HevBridge_start(JNIEnv *env, jobject thiz,
                                      jint tun_fd, jstring host, jint port,
                                      jstring user, jstring pass, jstring proto) {
    if (g_ctx) { LOGE("already started"); return; }
    const char *c_host = (*env)->GetStringUTFChars(env, host, NULL);
    const char *c_user = (*env)->GetStringUTFChars(env, user, NULL);
    const char *c_pass = (*env)->GetStringUTFChars(env, pass, NULL);
    const char *c_proto = (*env)->GetStringUTFChars(env, proto, NULL);

    hev_config_t cfg = {0};
    cfg.tunnel.mtu = 1500;
    cfg.tunnel.ipv4 = "10.8.0.1";
    cfg.tunnel.ipv4_mask = "255.255.255.0";
    cfg.tunnel.ipv6 = "fc00::1";
    cfg.tunnel.ipv6_mask = "fc00::";
    cfg.tunnel.udp_timeout = 60;
    cfg.misc.task_stack_size = 16384;
    cfg.misc.log_level = 2;
    cfg.misc.log_file = NULL;
    cfg.misc.log_cb = NULL;

    if (strcmp(c_proto, "socks5") == 0) {
        cfg.proxy.type = HEV_PROXY_SOCKS5;
    } else {
        cfg.proxy.type = HEV_PROXY_HTTP;
    }
    cfg.proxy.address.host = c_host;
    cfg.proxy.address.port = (uint16_t)port;
    cfg.proxy.auth.username = c_user;
    cfg.proxy.auth.password = c_pass;

    g_ctx = hev_ctx_new(&cfg);
    if (!g_ctx) { LOGE("hev_ctx_new failed"); goto done; }

    g_tun_fd = dup(tun_fd);
    if (hev_ctx_run(g_ctx, g_tun_fd) != 0) {
        LOGE("hev_ctx_run failed");
        hev_ctx_free(g_ctx); g_ctx = NULL;
        close(g_tun_fd); g_tun_fd = -1;
    }

done:
    (*env)->ReleaseStringUTFChars(env, host, c_host);
    (*env)->ReleaseStringUTFChars(env, user, c_user);
    (*env)->ReleaseStringUTFChars(env, pass, c_pass);
    (*env)->ReleaseStringUTFChars(env, proto, c_proto);
}

JNIEXPORT void JNICALL
Java_com_zyxproxy_app_HevBridge_stop(JNIEnv *env, jobject thiz) {
    if (g_ctx) {
        hev_ctx_stop(g_ctx);
        hev_ctx_free(g_ctx);
        g_ctx = NULL;
    }
    if (g_tun_fd >= 0) { close(g_tun_fd); g_tun_fd = -1; }
}
