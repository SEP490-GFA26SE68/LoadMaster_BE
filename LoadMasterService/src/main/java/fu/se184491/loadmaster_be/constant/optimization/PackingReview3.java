package fu.se184491.loadmaster_be.constant.optimization;

/**
 * Cờ luật xếp hàng Review 3 phía Java ({@code loadmaster.packing.review3}, biến môi trường {@code PACKING_REVIEW3}, mặc
 * định bật từ Review 3 giai đoạn 7), cùng tên biến với cờ {@code PACKING_REVIEW3} của OptimizeService. Bật thì tải trục chỉ còn là số tham khảo
 * (không chặn chỉnh tay, không loại xe) và luật "bắt buộc xếp" không còn chặn lần chạy tối ưu. Java không chặn vì trọng
 * tâm ở đâu; trọng tâm vẫn tính và lưu như cũ.
 */
public final class PackingReview3 {

    /** Biểu thức đọc cờ cho {@code @Value}. */
    public static final String FLAG = "${loadmaster.packing.review3:true}";

    private PackingReview3() {
    }
}
