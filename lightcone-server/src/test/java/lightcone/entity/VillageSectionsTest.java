package lightcone.entity;

import net.minecraft.core.SectionPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 靠近村莊的分段必須和原本的走訪順序選到同一個。 */
class VillageSectionsTest {

    @Test
    void keepsTheFirstClosestSection() {
        final SectionPos center = SectionPos.of(0, 0, 0);
        final SectionPos chosen = VillageSections.closest(center, 1, section -> {
            if (section.getX() == 0 && section.getY() == 0 && section.getZ() == 0) {
                return 4;
            }
            if (section.getY() == 0 && section.getZ() == 0 && (section.getX() == -1 || section.getX() == 1)) {
                return 2;
            }
            return 5;
        });
        assertEquals(SectionPos.of(-1, 0, 0), chosen);
    }

    @Test
    void staysWhenNothingIsCloser() {
        final SectionPos center = SectionPos.of(3, 1, -2);
        final SectionPos chosen = VillageSections.closest(center, 1, section -> 3);
        assertEquals(center, chosen);
    }
}
