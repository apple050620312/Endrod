package org.bukkit.craftbukkit.entity;

import lightcone.plugin.AsyncReads;

/** 測試用。擁有權檢查失敗時會問 {@link AsyncReads#isAllowed}，那裡只看外掛直接呼叫的方法名稱。 */
public final class HandleProbe {

    private HandleProbe() {}

    public static boolean getHandle() {
        return AsyncReads.isAllowed();
    }

    public static boolean setVelocity() {
        return getHandle();
    }
}
