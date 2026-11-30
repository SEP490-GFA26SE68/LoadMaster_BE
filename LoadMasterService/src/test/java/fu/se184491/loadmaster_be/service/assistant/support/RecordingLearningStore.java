package fu.se184491.loadmaster_be.service.assistant.support;

import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Kho tín hiệu giả: ghi lại mọi lần ghi để test xem; {@link #available} do test đặt. Không đụng DB. */
public final class RecordingLearningStore implements LearningStore {

    public record Card(String cardId, long messageId, String type, String tripCode, int itemCount, Instant at) {
    }

    public record Decision(String cardId, String status, int okCount, List<String> failCodes, Instant at) {
    }

    public record Feedback(long messageId, Rating rating, Reason reason, String note, Instant at) {
    }

    public boolean available = true;
    public final List<TurnFailure> failures = new ArrayList<>();
    public final List<Card> cards = new ArrayList<>();
    public final List<Decision> decisions = new ArrayList<>();
    public final List<Feedback> feedbacks = new ArrayList<>();

    @Override
    public boolean available() {
        return available;
    }

    @Override
    public void failure(TurnFailure failure) {
        failures.add(failure);
    }

    @Override
    public void card(String cardId, long messageId, String type, String tripCode, int itemCount, Instant at) {
        cards.add(new Card(cardId, messageId, type, tripCode, itemCount, at));
    }

    @Override
    public void cardDecided(String cardId, String status, int okCount, List<String> failCodes, Instant at) {
        decisions.add(new Decision(cardId, status, okCount, failCodes, at));
    }

    @Override
    public void feedback(long messageId, Rating rating, Reason reason, String note, Instant at) {
        feedbacks.add(new Feedback(messageId, rating, reason, note, at));
    }

    @Override
    public Signals signals(Instant since) {
        return Signals.NONE;
    }

    @Override
    public List<WeakQuestion> weakQuestions(Instant since, int limit) {
        return List.of();
    }
}
