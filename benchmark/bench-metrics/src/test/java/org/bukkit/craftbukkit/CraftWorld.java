package org.bukkit.craftbukkit;

import net.minecraft.server.level.ServerLevel;

/** 測試替身：只有量測外掛用到的成員。 */
public final class CraftWorld {

    private final ServerLevel level = new ServerLevel();

    public ServerLevel getHandle() {
        return this.level;
    }
}
