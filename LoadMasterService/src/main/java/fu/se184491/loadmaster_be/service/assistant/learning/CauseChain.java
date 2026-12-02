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

    /**
     * Chuỗi tên lớp của {@code error} và các nguyên nhân bên trong (từ ngoài vào, tối đa {@value #MAX_DEPTH} tầng), nối bằng
     * {@code " > "}, ví dụ {@code "CannotCreateTransactionException > PSQLException"}. Chỉ có tên lớp, không thông điệp và không
     * stack: đây là thứ duy nhất đủ an toàn để ghi log khi lỗi có thể mang chữ của người dùng (PostgreSQL ghi cả hàng vào
     * thông điệp: {@code Failing row contains (…)}). Lỗi {@code null} cho chuỗi rỗng.
     */
    public static String classNames(Throwable error) {
        StringBuilder names = new StringBuilder();
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++, current = current.getCause()) {
            if (depth > 0) {
                names.append(" > ");
            }
            names.append(current.getClass().getSimpleName());
        }
        return names.toString();
    }
}
