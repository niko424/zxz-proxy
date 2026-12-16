LOCAL_PATH := $(call my-dir)
include $(LOCAL_PATH)/hev-socks5-tunnel/jni/Android.mk

include $(CLEAR_VARS)
LOCAL_MODULE := hev-jni
LOCAL_SRC_FILES := hev_jni.c
LOCAL_C_INCLUDES += $(LOCAL_PATH)/hev-socks5-tunnel/src
LOCAL_STATIC_LIBRARIES := hev-socks5-tunnel
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)
