package fu.se184491.loadmaster_be.constant.trip;

import java.util.List;

public enum TripStatus {
    DRAFT, PLANNED, LOADING, IN_TRANSIT, DELIVERED, CANCELLED;

    public static final List<TripStatus> UNFINISHED = List.of(DRAFT, PLANNED, LOADING, IN_TRANSIT);

    /** Chuyến chưa gán tài xế mà tài xế được xin nhận: Nháp, Đã lập kế hoạch, Đang xếp hàng. */
    public static final List<TripStatus> CLAIMABLE = List.of(DRAFT, PLANNED, LOADING);

    public boolean isClaimable() {
        return CLAIMABLE.contains(this);
    }
}
