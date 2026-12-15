package com.asu.ysmrelay.upload;

/** 探测、传输结束和审核入库共用一份配额判断。0 表示不限制。 */
record UploadQuota(long perPlayer, long total) {
    enum Limit { NONE, PERSONAL, TOTAL }

    Limit check(long size, long playerBytes, long allBytes, boolean whitelisted) {
        if (!whitelisted && perPlayer > 0 && size > perPlayer - playerBytes) {
            return Limit.PERSONAL;
        }
        return total > 0 && size > total - allBytes ? Limit.TOTAL : Limit.NONE;
    }

    static long add(long used, long size) {
        return size > Long.MAX_VALUE - used ? Long.MAX_VALUE : used + size;
    }
}
