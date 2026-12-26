package net.tfminecraft.activitytf.models;

import java.util.Locale;

/** A goal of the return week, in menu order. */
public enum ReturnGoal {
    MINUTES,
    TASKS,
    DAYS,
    POINTS,
    /** Every other goal. */
    ALL;

    /** Its name in return.yml, returns.yml and messages.yml. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
