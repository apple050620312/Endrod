package org.bukkit.craftbukkit.entity;

import lightcone.plugin.AsyncReads;

/** 測試用。擁有權檢查失敗時會問 {@link AsyncReads#isAllowed()}，那裡看的是要求檢查的類別與方法。 */
public final class HandleProbe {

    private HandleProbe() {}

    public static boolean getHandle() {
        return AsyncReads.isAllowed() && AsyncReads.isAllowed("Accessing entity state off owning region's thread");
    }

    /** 實際的方法也是先取得內部物件再寫入。 */
    public static boolean setHealth() {
        return getHandle();
    }

    public static boolean sendEquipmentChange() {
        return getHandle();
    }

    public static boolean sendPotionEffectChange() {
        return getHandle();
    }

    public static boolean sendPotionEffectChangeRemove() {
        return getHandle();
    }

    public static boolean sendEntityEffect() {
        return getHandle();
    }

    public static boolean sendBlockDamage() {
        return getHandle();
    }

    public static boolean playHurtAnimation() {
        return getHandle();
    }

    public static boolean playEffect() {
        return getHandle();
    }

    public static boolean swingMainHand() {
        return getHandle();
    }

    /** 自己要求檢查的方法，沒有列在可以放行的清單裡。 */
    public static boolean teleport() {
        return AsyncReads.isAllowed() || AsyncReads.isAllowed("Cannot teleport entity async");
    }

    public static boolean kick() {
        AsyncReads.denyAsync("player kick");
        return true;
    }
}
