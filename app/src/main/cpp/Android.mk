LOCAL_PATH := $(call my-dir)
HEV_DIR := $(LOCAL_PATH)/hev-socks5-tunnel
include $(HEV_DIR)/Android.mk

include $(CLEAR_VARS)
LOCAL_MODULE := hev-jni
LOCAL_SRC_FILES := hev-socks5-tunnel/hev_jni.c
LOCAL_C_INCLUDES += $(HEV_DIR)/src
LOCAL_SHARED_LIBRARIES := hev-socks5-tunnel
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)
