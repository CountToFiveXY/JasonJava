package jasonjava.handler;

import java.util.Objects;

public record TaskCommand(TaskType type, int repeat) {
    public TaskCommand {
        Objects.requireNonNull(type, "type");
        boolean supportsRepeat = type == TaskType.REFILL_ADS || type == TaskType.EVENT;
        if (!supportsRepeat && repeat != 1) {
            throw new IllegalArgumentException(type + " does not support repeat");
        }
        if (supportsRepeat && (repeat < 1 || repeat > 99)) {
            throw new IllegalArgumentException(type + " repeat must be between 1 and 99");
        }
    }

    public static TaskCommand reset() {
        return new TaskCommand(TaskType.RESET, 1);
    }

    public static TaskCommand startGame() {
        return new TaskCommand(TaskType.START_GAME, 1);
    }

    public static TaskCommand closeGame() {
        return new TaskCommand(TaskType.CLOSE_GAME, 1);
    }

    public static TaskCommand window() {
        return new TaskCommand(TaskType.WINDOW, 1);
    }

    public static TaskCommand gameMode() {
        return new TaskCommand(TaskType.GAME_MODE, 1);
    }
}
