package io.github.apple050620312.lightcone.compat.mechanics;

import java.util.function.Consumer;

/**
 * 一種機關。
 *
 * @param ticks 記錄幾個 tick
 * @param bot 需要一名模擬玩家待在旁邊
 * @param build 第 0 個 tick 執行，蓋出機關並登記要記錄的內容與之後的動作
 */
record Scene(String name, Kind kind, int ticks, boolean bot, Consumer<Stage> build) {}
