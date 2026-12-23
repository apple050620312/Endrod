package org.bukkit.craftbukkit.scoreboard;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Score;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.scoreboard.Criteria;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 外掛改分數時，從寫入到送出都要持有記分板的鎖。沒有的話，兩個區域同時更新時，後寫入的值可能先送出，
 * 客戶端就停在舊的分數。
 */
class ScoreLockTest {

    /** 記錄每次通知時有沒有持有鎖；真正的伺服器在這裡把分數送給客戶端。 */
    private static final class Board extends Scoreboard {
        private final List<Boolean> locked = new ArrayList<>();

        @Override
        protected void onScoreChanged(final ScoreHolder owner, final Objective objective, final Score score) {
            this.locked.add(Thread.holdsLock(this));
        }

        @Override
        protected void onScoreLockChanged(final ScoreHolder owner, final Objective objective) {
            this.locked.add(Thread.holdsLock(this));
        }
    }

    private final Board board = new Board();

    @BeforeAll
    static void bootstrap() throws ReflectiveOperationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 準則的常數在類別初始化時向伺服器查詢，沒有伺服器就無法載入
        final Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        final Object before = field.get(null);
        field.set(null, Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[] {Server.class},
            (proxy, method, args) -> method.getName().equals("getScoreboardCriteria") ? CraftCriteria.getFromBukkit((String)args[0]) : null));
        try {
            Class.forName(Criteria.class.getName());
        } finally {
            field.set(null, before);
        }
    }

    private CraftScore score(final ObjectiveCriteria criteria) {
        this.board.addObjective("x", criteria, net.minecraft.network.chat.Component.literal("x"), ObjectiveCriteria.RenderType.INTEGER, false, null);
        return (CraftScore)new CraftScoreboard(this.board).getObjective("x").getScore("側邊欄");
    }

    /** @param times 應該通知幾次 */
    private void check(final int times) {
        assertEquals(java.util.Collections.nCopies(times, true), this.board.locked);
    }

    @Test
    void 設定分數() {
        final CraftScore score = this.score(ObjectiveCriteria.DUMMY);
        this.board.getOrCreatePlayerScore(ScoreHolder.forNameOnly("側邊欄"), this.board.getObjective("x"));
        this.board.locked.clear();
        score.setScore(5);
        this.check(1);
        assertEquals(5, score.getScore());
    }

    @Test
    void 設定顯示名稱() {
        final CraftScore score = this.score(ObjectiveCriteria.DUMMY);
        score.setScore(1);
        this.board.getOrCreatePlayerScore(ScoreHolder.forNameOnly("側邊欄"), this.board.getObjective("x"))
            .display(net.minecraft.network.chat.Component.literal("名稱"));
        this.board.locked.clear();
        score.customName(null); // 轉換文字需要完整的伺服器，這裡只測清除
        this.check(1);
    }

    @Test
    void 設定數字格式() {
        final CraftScore score = this.score(ObjectiveCriteria.DUMMY);
        score.setScore(1);
        this.board.locked.clear();
        score.numberFormat(io.papermc.paper.scoreboard.numbers.NumberFormat.blank());
        score.numberFormat(null);
        this.check(2);
    }

    @Test
    void 開關觸發器() {
        final CraftScore score = this.score(ObjectiveCriteria.TRIGGER);
        score.setScore(1);
        this.board.locked.clear();
        score.setTriggerable(true);
        score.setTriggerable(false);
        this.check(2);
    }
}
