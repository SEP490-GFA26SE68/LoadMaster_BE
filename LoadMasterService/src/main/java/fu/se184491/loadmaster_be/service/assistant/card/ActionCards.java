package fu.se184491.loadmaster_be.service.assistant.card;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Mọi loại thẻ điều phối của máy chủ, tra theo tên loại. Hai bean cùng loại là lỗi khởi động. */
@Component
public class ActionCards {

    private final Map<String, ActionCard> byType = new LinkedHashMap<>();

    public ActionCards(List<ActionCard> cards) {
        for (ActionCard card : cards) {
            if (byType.putIfAbsent(card.type(), card) != null) {
                throw new IllegalStateException("Hai thẻ cùng loại " + card.type());
            }
        }
    }

    /** Thẻ của một loại; trống khi máy chủ không có loại đó. */
    public Optional<ActionCard> find(String type) {
        return Optional.ofNullable(type == null ? null : byType.get(type));
    }
}
