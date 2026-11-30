package fu.se184491.loadmaster_be.service.assistant.learning;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Dò chuỗi nguyên nhân của một lỗi: dùng chung cho chỗ phân loại lỗi DB của lượt hỏi và của kho tín hiệu học. */
class CauseChainTest {

    @Test
    void findsTheErrorItselfOrAnyCauseInsideIt() {
        IllegalStateException deep = new IllegalStateException("sâu");
        RuntimeException error = new RuntimeException("ngoài", new IllegalArgumentException("giữa", deep));

        assertThat(CauseChain.contains(error, RuntimeException.class)).as("chính nó").isTrue();
        assertThat(CauseChain.contains(error, IllegalArgumentException.class)).isTrue();
        assertThat(CauseChain.contains(error, IllegalStateException.class)).isTrue();
    }

    @Test
    void matchesSubclassesAndAnyOfSeveralTypes() {
        RuntimeException error = new RuntimeException("ngoài", new IllegalStateException("trong"));

        assertThat(CauseChain.contains(error, IllegalStateException.class, UnsupportedOperationException.class)).isTrue();
        assertThat(CauseChain.contains(new IllegalStateException(), RuntimeException.class)).isTrue();
        assertThat(CauseChain.contains(error, UnsupportedOperationException.class, ArithmeticException.class)).isFalse();
    }

    @Test
    void nothingMatchesNullOrAnEmptyTypeList() {
        assertThat(CauseChain.contains(null, RuntimeException.class)).isFalse();
        assertThat(CauseChain.contains(new RuntimeException("x"))).isFalse();
    }

    @Test
    void looksAtMostTenLevelsDeep() {
        Throwable chain = new IllegalStateException("đáy");
        for (int level = 0; level < 9; level++) {
            chain = new RuntimeException("tầng " + level, chain);
        }
        assertThat(CauseChain.contains(chain, IllegalStateException.class)).as("ở tầng thứ 10").isTrue();

        Throwable tooDeep = new RuntimeException("tầng 11", chain);
        assertThat(CauseChain.contains(tooDeep, IllegalStateException.class)).as("ở tầng thứ 11").isFalse();
    }

    @Test
    void aCyclicCauseChainEndsInsteadOfLoopingForever() {
        RuntimeException first = new RuntimeException("một");
        RuntimeException second = new RuntimeException("hai", first);
        first.initCause(second);

        assertThat(CauseChain.contains(first, IllegalStateException.class)).isFalse();
    }
}
