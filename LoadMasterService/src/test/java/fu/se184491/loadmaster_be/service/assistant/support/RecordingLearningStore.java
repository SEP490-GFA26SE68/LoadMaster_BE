package fu.se184491.loadmaster_be.service.assistant.support;

import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Kho tín hiệu giả: ghi lại mọi lần ghi để test xem; {@link #available}, {@link #feedbackStored} và {@link #failureError}
 * do test đặt. Không đụng DB.
 */
public final class RecordingLearningStore implements LearningStore {

    public record Card(String cardId, long messageId, String type, String tripCode, int itemCount, Instant at) {
    }

    public record Decision(String cardId, String status, int okCount, List<String> failCodes, Instant at) {
    }

    public record Feedback(long messageId, Rating rating, Reason reason, String note, Instant at) {
    }

    public boolean available = true;
    /** Giá trị {@link #feedback} trả về: {@code false} là mô phỏng lần ghi đánh giá không thành. */
    public boolean feedbackStored = true;
    /** Nếu đặt, {@link #failure} ghi nhận lời gọi rồi ném lỗi này (mô phỏng lỗi lập trình trong kho). */
    public RuntimeException failureError;
    public int failureCalls;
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
        failureCalls++;
        if (failureError != null) {
            throw failureError;
        }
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
    public boolean feedback(long messageId, Rating rating, Reason reason, String note, Instant at) {
        feedbacks.add(new Feedback(messageId, rating, reason, note, at));
        return feedbackStored;
    }

    @Override
    public Signals signals(Instant since) {
        return Signals.NONE;
    }

    @Override
    public List<WeakQuestion> weakQuestions(Instant since, int limit) {
        return List.of();
    }

    @Override
    public Activity activity(Instant since) {
        return Activity.NONE;
    }

    @Override
    public List<WeakQuestion> handoffQuestions(Instant since, int limit) {
        return List.of();
    }
}
