package net.minecraft.server.level;

import io.papermc.paper.threadedregions.ThreadedRegionizer;

/** 測試替身：只有量測外掛用到的成員。 */
public final class ServerLevel {

    public final ThreadedRegionizer regioniser = new ThreadedRegionizer();
}
