package net.tfminecraft.activitytf.models;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Set;
import java.util.TreeSet;

/** One account's playtime history and its return week. Tasks can be recorded off the main thread, so it locks. */
public class ReturnData {

    public enum Phase {
        NONE,
        /** Offered, not started: it does not run out. */
        OFFERED,
        /** The week runs. */
        OPEN,
        /** The week is over, reached goals can still be claimed. */
        CLAIMING
    }

    private long firstSeen;
    private long lastSeen;
    private int activeMinutes;

    private long offeredAt;
    private long startedAt;
    private long endsAt;
    private int minutes;
    private String day = "";
    private int dayMinutes;
    private int points;
    private final Set<String> days = new TreeSet<>();
    private final Set<String> tasks = new TreeSet<>();
    private final Set<ReturnGoal> claimed = EnumSet.noneOf(ReturnGoal.class);

    public ReturnData(long firstSeen, long lastSeen, int activeMinutes) {
        this.firstSeen = firstSeen;
        this.lastSeen = lastSeen;
        this.activeMinutes = Math.max(0, activeMinutes);
    }

    public static ReturnData read(ConfigurationSection entry) {
        ReturnData data = new ReturnData(entry.getLong("first-seen"), entry.getLong("last-seen"),
            entry.getInt("active-minutes"));
        data.offeredAt = entry.getLong("offered-at");
        data.startedAt = entry.getLong("started-at");
        data.endsAt = entry.getLong("ends-at");
        data.minutes = Math.max(0, entry.getInt("minutes"));
        data.day = entry.getString("day", "");
        data.dayMinutes = Math.max(0, entry.getInt("day-minutes"));
        data.points = Math.max(0, entry.getInt("points"));
        data.days.addAll(entry.getStringList("days"));
        data.tasks.addAll(entry.getStringList("tasks"));
        for (ReturnGoal goal : ReturnGoal.values()) {
            if (entry.getStringList("claimed").contains(goal.key())) {
                data.claimed.add(goal);
            }
        }
        return data;
    }

    public synchronized void write(ConfigurationSection entry) {
        entry.set("first-seen", firstSeen);
        entry.set("last-seen", lastSeen);
        entry.set("active-minutes", activeMinutes);
        if (offeredAt == 0 && startedAt == 0) {
            return;
        }
        entry.set("offered-at", offeredAt);
        entry.set("started-at", startedAt);
        entry.set("ends-at", endsAt);
        entry.set("minutes", minutes);
        entry.set("day", day);
        entry.set("day-minutes", dayMinutes);
        entry.set("points", points);
        entry.set("days", new ArrayList<>(days));
        entry.set("tasks", new ArrayList<>(tasks));
        entry.set("claimed", claimed.stream().map(ReturnGoal::key).toList());
    }

    public synchronized long firstSeen() {
        return firstSeen;
    }

    /** When the account was last online, 0 when nobody knows. */
    public synchronized long lastSeen() {
        return lastSeen;
    }

    public synchronized void seen(long now) {
        lastSeen = now;
    }

    /** Time nobody could play is not time away. */
    public synchronized void skip(long millis) {
        if (lastSeen > 0) {
            lastSeen += millis;
        }
    }

    public synchronized int activeMinutes() {
        return activeMinutes;
    }

    public synchronized long startedAt() {
        return startedAt;
    }

    public synchronized long endsAt() {
        return endsAt;
    }

    public synchronized Phase phase(long now, long claimMillis) {
        if (offeredAt > 0) {
            return Phase.OFFERED;
        }
        if (startedAt == 0 || now >= endsAt + claimMillis) {
            return Phase.NONE;
        }
        return now < endsAt ? Phase.OPEN : Phase.CLAIMING;
    }

    /** A new offer, with nothing left of an earlier week. */
    public synchronized void offer(long now) {
        offeredAt = now;
        startedAt = 0;
        endsAt = 0;
        minutes = 0;
        day = "";
        dayMinutes = 0;
        points = 0;
        days.clear();
        tasks.clear();
        claimed.clear();
    }

    /** Starts the offered week. Minutes from before count, and today is a played day once they reach the goal. */
    public synchronized void start(long now, long windowMillis, String today, int minutesPerDay) {
        offeredAt = 0;
        startedAt = now;
        endsAt = now + windowMillis;
        if (day.equals(today) && dayMinutes >= minutesPerDay) {
            days.add(today);
        }
    }

    /** An active minute, which only feeds the return week while {@code counts}. */
    public synchronized void addMinute(boolean counts, String today, int minutesPerDay) {
        activeMinutes++;
        if (!counts) {
            return;
        }
        if (!day.equals(today)) {
            day = today;
            dayMinutes = 0;
        }
        minutes++;
        dayMinutes++;
        if (offeredAt == 0 && dayMinutes >= minutesPerDay) {
            days.add(today);
        }
    }

    public synchronized void addTask(String id) {
        tasks.add(id);
    }

    public synchronized void addPoints(int earned) {
        points += earned;
    }

    public synchronized int minutes() {
        return minutes;
    }

    /** How far the week is on {@code goal}; ALL has no count of its own. */
    public synchronized int progress(ReturnGoal goal) {
        return switch (goal) {
            case MINUTES -> minutes;
            case TASKS -> tasks.size();
            case DAYS -> days.size();
            case POINTS -> points;
            case ALL -> 0;
        };
    }

    public synchronized boolean claimed(ReturnGoal goal) {
        return claimed.contains(goal);
    }

    public synchronized void setClaimed(ReturnGoal goal, boolean value) {
        if (value) {
            claimed.add(goal);
        } else {
            claimed.remove(goal);
        }
    }
}
