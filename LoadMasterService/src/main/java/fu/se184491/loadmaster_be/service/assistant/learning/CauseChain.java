package fu.se184491.loadmaster_be.service.assistant.learning;

/**
 * Dò chuỗi nguyên nhân của một lỗi: lượt hỏi bị bọc một hai lớp ngoại lệ vẫn nhận ra lỗi DB nằm bên trong. Dùng chung cho
 * chỗ quyết định có ghi lượt hỏng hay không ({@code AssistantService}) và chỗ phân biệt "chưa có bảng" với "DB không với
 * tới" ({@link JdbcLearningStore}).
 */
public final class CauseChain {

    /** Dò tối đa chừng này tầng: chuỗi nguyên nhân vòng tròn (hiếm nhưng có) không làm treo nơi gọi. */
    static final int MAX_DEPTH = 10;

    private CauseChain() {
    }

    /** {@code error} hay một nguyên nhân bên trong nó (tối đa {@value #MAX_DEPTH} tầng) thuộc một trong các loại {@code types}. */
    @SafeVarargs
    public static boolean contains(Throwable error, Class<? extends Throwable>... types) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++, current = current.getCause()) {
            for (Class<? extends Throwable> type : types) {
                if (type.isInstance(current)) {
                    return true;
                }
            }
        }
        return false;
    }
}
