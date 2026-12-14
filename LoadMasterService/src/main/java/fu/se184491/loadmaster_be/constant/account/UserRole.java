package fu.se184491.loadmaster_be.constant.account;

public enum UserRole {

    SYSTEM_ADMIN,
    SYSTEM_MANAGER,
    SYSTEM_SUPPORTER,

    ADMIN,
    MANAGER,

    DISPATCHER,
    DRIVER,
    WAREHOUSE_WORKER;

    public boolean requiresWorkRegion() {
        return this == DISPATCHER || this == DRIVER || this == WAREHOUSE_WORKER;
    }
}
