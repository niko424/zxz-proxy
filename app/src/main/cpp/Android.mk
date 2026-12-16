LOCAL_PATH := $(call my-dir)

# 1) hev-socks5-tunnel (static + shared)
include $(LOCAL_PATH)/hev-socks5-tunnel/jni/Android.mk

# 2) JNI wrapper .so (link ke hev shared)
include $(CLEAR_VARS)
LOCAL_MODULE := hev-jni
LOCAL_SRC_FILES := hev_jni.c
LOCAL_C_INCLUDES += $(LOCAL_PATH)/hev-socks5-tunnel/src
LOCAL_SHARED_LIBRARIES := hev-socks5-tunnel
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)
