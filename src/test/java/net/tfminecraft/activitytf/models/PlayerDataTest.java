package net.tfminecraft.activitytf.models;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerDataTest {

    private static final String WEEK = "2026-09-07";
    private static final String DAY = "2026-09-09";
    private static final int MAX = 20;
    private static final int DAILY_MAX = 1000;
    private static final List<Integer> MILESTONES = List.of(10, 20);

    private static final ActivityDef VOTE = new ActivityDef("vote", "Vote", Material.PAPER, null, 1, 1, 5);
    private static final ActivityDef QUEST = new ActivityDef("quest", "Quest", Material.BOOK, null, 1, 1, 5);
    private static final ActivityDef INSTRUMENT =
        new ActivityDef("instrument", "Notes", Material.NOTE_BLOCK, null, 20, 1, 1);
    private static final ActivityDef UNCAPPED = new ActivityDef("free", "Free", Material.STONE, null, 1, 1, 0);

    private PlayerData data() {
        return new PlayerData(WEEK, DAY);
    }

    private RecordResult record(PlayerData data, ActivityDef def, int amount) {
        return data.record(amount, def, MAX, DAILY_MAX, MILESTONES);
    }

    private RecordResult forced(PlayerData data, ActivityDef def, int amount, int max) {
        return data.recordForced(amount, def, max, MILESTONES);
    }

    @Test
    void aForcedRecordIgnoresTheActivityCapAndTodaysBudget() {
        PlayerData data = data();

        RecordResult result = forced(data, VOTE, 50, 100);

        assertEquals(50, result.pointsAwarded());
        assertEquals(Recorded.RECORDED, result.outcome());
        assertEquals(50, data.points());
        assertEquals(50, data.count("vote"));
        assertEquals(0, data.dailyPoints());
    }

    @Test
    void aForcedRecordStillStopsAtTheWeeklyMaximumAndSaysSo() {
        PlayerData data = data();

        RecordResult clamped = forced(data, VOTE, 50, MAX);

        assertEquals(MAX, clamped.pointsAwarded());
        assertEquals(Recorded.WEEKLY_CLAMPED, clamped.outcome());
        assertEquals(MAX, data.points());

        RecordResult full = forced(data, VOTE, 10, MAX);
        assertEquals(0, full.pointsAwarded());
        assertEquals(Recorded.WEEKLY_MAX, full.outcome());
        assertEquals(MAX, data.points());
        assertEquals(60, data.count("vote"));
    }

    @Test
    void aForcedRecordPartWayToThePointIsStillRecorded() {
        PlayerData data = data();

        RecordResult result = forced(data, INSTRUMENT, 5, MAX);

        assertEquals(0, result.pointsAwarded());
        assertEquals(Recorded.RECORDED, result.outcome());
        assertEquals(5, data.count("instrument"));
    }

    @Test
    void aForcedAwardThatSaturatesFillsTheBarInsteadOfWrappingIt() {
        ActivityDef rich = new ActivityDef("boss", "Boss", Material.STONE, null, 1, 2500, 0);
        PlayerData data = data();
        data.addPoints(15, MAX);
        data.setClaimedPoints(10);
        assertEquals(Integer.MAX_VALUE, rich.rawWorth(1_000_000));

        RecordResult result = forced(data, rich, 1_000_000, MAX);

        assertEquals(MAX, data.points());
        assertTrue(data.points() >= data.claimedPoints(), "points=" + data.points());
        assertEquals(MAX - 15, result.pointsAwarded());
        assertEquals(Recorded.WEEKLY_CLAMPED, result.outcome());
    }

    @Test
    void aForcedRecordStillCountsMilestonesReached() {
        PlayerData data = data();

        assertEquals(MILESTONES.size(), forced(data, VOTE, 50, MAX).milestonesReached());
    }

    @Test
    void aForcedAwardIsNotRefundedByAReroll() {
        PlayerData data = data();
        record(data, QUEST, 3);
        assertEquals(3, data.dailyPoints());
        forced(data, VOTE, 50, 100);
        assertEquals(53, data.points());

        data.reroll(List.of("vote"), 100);

        assertEquals(50, data.points());
        assertEquals(0, data.dailyPoints());
    }

    @Test
    void eachActionIsWorthItsPoints() {
        PlayerData data = data();

        RecordResult result = record(data, VOTE, 1);

        assertEquals(1, result.pointsAwarded());
        assertEquals(1, data.points());
    }

    @Test
    void dailyCapStopsFurtherAwardsButStillCounts() {
        PlayerData data = data();

        record(data, VOTE, 5);
        RecordResult sixth = record(data, VOTE, 1);

        assertEquals(0, sixth.pointsAwarded());
        assertEquals(5, data.points());
        assertEquals(6, data.count("vote"));
    }

    @Test
    void everyGroupsActionsIntoOneAward() {
        PlayerData data = data();

        assertEquals(0, record(data, INSTRUMENT, 19).pointsAwarded());
        assertEquals(1, record(data, INSTRUMENT, 1).pointsAwarded());
        assertEquals(0, record(data, INSTRUMENT, 20).pointsAwarded());
        assertEquals(1, data.points());
    }

    @Test
    void uncappedActivityKeepsAwarding() {
        PlayerData data = data();

        record(data, UNCAPPED, 15);

        assertEquals(15, data.points());
    }

    @Test
    void twoDaysOfVotingAndQuestsMaxTheBar() {
        PlayerData data = data();

        record(data, VOTE, 5);
        record(data, QUEST, 5);
        data.roll(WEEK, "2026-09-10");
        record(data, VOTE, 5);
        record(data, QUEST, 5);

        assertEquals(MAX, data.points());
        assertEquals(2, data.claimable(MILESTONES));
    }

    @Test
    void milestonesFireOnlyOnTheCrossing() {
        PlayerData data = data();

        assertEquals(0, record(data, UNCAPPED, 9).milestonesReached());
        assertEquals(1, record(data, UNCAPPED, 1).milestonesReached());
        assertEquals(0, record(data, UNCAPPED, 5).milestonesReached());
        assertEquals(1, record(data, UNCAPPED, 5).milestonesReached());
    }

    @Test
    void oneCallCanCrossTwoMilestones() {
        PlayerData data = data();

        assertEquals(2, record(data, UNCAPPED, 20).milestonesReached());
        assertEquals(2, data.claimable(MILESTONES));
    }

    @Test
    void pointsClampAtMaxAndAwardedReflectsTheClampedDelta() {
        PlayerData data = data();
        data.addPoints(18, MAX);

        RecordResult result = record(data, UNCAPPED, 5);

        assertEquals(2, result.pointsAwarded());
        assertEquals(MAX, data.points());
        assertEquals(0, record(data, UNCAPPED, 5).pointsAwarded());
    }

    @Test
    void claimingRemovesFromClaimable() {
        PlayerData data = data();
        record(data, UNCAPPED, 10);

        data.setClaimedPoints(10);

        assertEquals(0, data.claimable(MILESTONES));
        record(data, UNCAPPED, 10);
        assertEquals(1, data.claimable(MILESTONES));
    }

    @Test
    void addingLowerMilestonesDoesNotReviveAPaidClaim() {
        PlayerData data = data();
        record(data, UNCAPPED, 10);
        data.setClaimedPoints(10);

        assertEquals(0, data.claimable(List.of(5, 10, 15, 20)));
    }

    @Test
    void addPointsClampsNegativeValuesAtZero() {
        PlayerData data = data();

        data.addPoints(-50, MAX);

        assertEquals(0, data.points());
    }

    @Test
    void aHugeAmountSaturatesInsteadOfWrappingNegative() {
        PlayerData data = data();

        record(data, VOTE, Integer.MAX_VALUE);
        RecordResult again = record(data, VOTE, Integer.MAX_VALUE);

        assertEquals(Integer.MAX_VALUE, data.count("vote"));
        assertEquals(0, again.pointsAwarded());
        assertEquals(5, data.points());
    }

    @Test
    void worthDoesNotOverflowOnHugeCounts() {
        ActivityDef rich = new ActivityDef("rich", "Rich", Material.STONE, null, 1, 1_000_000, 0);

        assertEquals(Integer.MAX_VALUE, rich.worth(Integer.MAX_VALUE));
    }

    @Test
    void clampPullsLegacyPointsDownToTheBar() {
        PlayerData data = new PlayerData(100, 0, WEEK, DAY, 0, java.util.Map.of());

        assertTrue(data.clamp(MAX));
        assertEquals(MAX, data.points());
        assertEquals(2, data.claimable(MILESTONES));
        assertFalse(data.clamp(MAX));
    }

    @Test
    void newWeekWipesEverything() {
        PlayerData data = data();
        record(data, UNCAPPED, 10);
        data.setClaimedPoints(10);

        assertTrue(data.roll("2026-09-14", "2026-09-14"));

        assertEquals(0, data.points());
        assertEquals(0, data.claimedPoints());
        assertEquals(0, data.count("free"));
    }

    @Test
    void newDayWipesOnlyTheDailyCounters() {
        PlayerData data = data();
        record(data, VOTE, 5);
        data.setClaimedPoints(10);

        assertTrue(data.roll(WEEK, "2026-09-10"));

        assertEquals(5, data.points());
        assertEquals(10, data.claimedPoints());
        assertEquals(0, data.count("vote"));
    }

    @Test
    void onlyCompletionsTheDailyMaximumCutAreMarkedUnpaidAndANewDayClearsThem() {
        PlayerData data = data();
        data.record(2, QUEST, MAX, 3, MILESTONES);
        assertTrue(data.unpaid().isEmpty(), "a fully paid completion was marked");

        data.record(2, VOTE, MAX, 3, MILESTONES);
        assertEquals(3, data.dailyPoints());
        assertTrue(data.isUnpaid("vote"), "a completion only partly paid was not marked");

        data.record(1, INSTRUMENT, MAX, 3, MILESTONES);
        assertFalse(data.isUnpaid("instrument"), "a step that earned nothing was marked");
        assertEquals(Recorded.DAILY_MAX, data.record(20, INSTRUMENT, MAX, 3, MILESTONES).outcome());
        assertTrue(data.isUnpaid("instrument"));
        assertFalse(data.isUnpaid("quest"));

        data.roll(WEEK, "2026-09-10");
        assertTrue(data.unpaid().isEmpty());
    }

    @Test
    void theNonVoteShareAloneDoesNotMarkATaskUnpaid() {
        PlayerData data = data();
        assertEquals(Recorded.VOTE_SHARE, data.record(2, QUEST, MAX, 4, 0, MILESTONES).outcome());
        data.record(3, QUEST, MAX, 4, 2, MILESTONES);
        assertEquals(2, data.dailyPoints());
        assertTrue(data.unpaid().isEmpty());

        PlayerData share = data();
        share.record(4, UNCAPPED, MAX, 10, 5, MILESTONES);
        share.record(7, UNCAPPED, MAX, 10, 5, MILESTONES);
        assertEquals(5, share.dailyPoints());
        assertTrue(share.unpaid().isEmpty(), "an award cut only by the non-vote share was marked");
    }

    @Test
    void sameWeekAndDayChangeNothing() {
        PlayerData data = data();
        record(data, VOTE, 1);

        assertFalse(data.roll(WEEK, DAY));

        assertEquals(1, data.count("vote"));
        assertEquals(1, data.points());
    }

    @Test
    void resetClearsTheWeekAndMovesTheKeys() {
        PlayerData data = data();
        record(data, UNCAPPED, 10);
        data.setClaimedPoints(10);

        data.reset("2026-09-14", "2026-09-14");

        assertEquals(0, data.points());
        assertEquals(0, data.claimedPoints());
        assertEquals(0, data.count("free"));
        assertEquals("2026-09-14", data.weekKey());
    }

    @Test
    void claimableCountsOnlyTheMilestonesReachedAndNotYetPaid() {
        PlayerData data = data();
        record(data, UNCAPPED, 15);
        data.setClaimedPoints(10);

        assertEquals(1, data.claimable(List.of(5, 10, 15, 20)));
    }

    @Test
    void droppingMilestonesAfterAFullClaimDoesNotReviveIt() {
        PlayerData data = data();
        record(data, UNCAPPED, MAX);
        data.setClaimedPoints(MAX);

        assertEquals(0, data.claimable(List.of(20)));
    }

    @Test
    void milestonesBelowAFullClaimAreNotReviveable() {
        PlayerData data = data();
        record(data, UNCAPPED, MAX);
        data.setClaimedPoints(MAX);

        assertEquals(0, data.claimable(List.of(7, 14)));
    }

    @Test
    void changingMilestonesStillExposesAReachableUnclaimedOne() {
        PlayerData data = data();
        record(data, UNCAPPED, 10);
        data.setClaimedPoints(10);
        record(data, UNCAPPED, 7);

        assertEquals(1, data.claimable(List.of(7, 14)));
    }

    @Test
    void partlyClaimedPointsOnlyOweTheRemainder() {
        PlayerData data = new PlayerData(20, 0, WEEK, DAY, 10, java.util.Map.of());

        assertEquals(2, data.claimable(List.of(5, 10, 15, 20)));
    }

    @Test
    void pointsShortOfAMilestoneDoNotOweIt() {
        PlayerData data = new PlayerData(45, 0, WEEK, DAY, 0, java.util.Map.of());

        assertEquals(2, data.claimable(List.of(20, 40, 60)));
    }

    @Test
    void claimableNeverGoesNegativeWhenClaimedPointsExceedsPoints() {
        PlayerData data = data();
        record(data, UNCAPPED, 5);

        data.setClaimedPoints(100);

        assertEquals(0, data.claimable(MILESTONES));
    }

    @Test
    void pointsPastTheDailyMaxAreLost() {
        PlayerData data = data();

        assertEquals(3, data.record(36, UNCAPPED, MAX, 3, MILESTONES).pointsAwarded());
        assertEquals(3, data.dailyPoints());
        assertEquals(3, data.points());

        assertEquals(0, data.record(10, UNCAPPED, MAX, 3, MILESTONES).pointsAwarded());
        assertEquals(3, data.points());

        data.roll(WEEK, "2026-09-10");
        assertEquals(0, data.dailyPoints());
        assertEquals(3, data.record(25, UNCAPPED, MAX, 3, MILESTONES).pointsAwarded());
        assertEquals(6, data.points());
    }

    @Test
    void productOwnerExampleTwoDaysOfThirtySixAndTwentyFive() {
        PlayerData data = data();
        int hugeMax = 1_000_000;
        int dailyMax = 10;

        RecordResult day1 = data.record(36, UNCAPPED, hugeMax, dailyMax, MILESTONES);
        assertEquals(10, day1.pointsAwarded());
        assertEquals(10, data.points());
        assertEquals(10, data.dailyPoints());

        data.roll(WEEK, "2026-09-10");

        RecordResult day2 = data.record(25, UNCAPPED, hugeMax, dailyMax, MILESTONES);
        assertEquals(10, day2.pointsAwarded());
        assertEquals(20, data.points());
        assertEquals(10, data.dailyPoints());
    }

    @Test
    void partiallyRemainingBudgetTrimsTheAward() {
        PlayerData data = data();
        int dailyMax = 10;

        data.record(8, UNCAPPED, MAX, dailyMax, MILESTONES);
        RecordResult result = data.record(5, UNCAPPED, MAX, dailyMax, MILESTONES);

        assertEquals(2, result.pointsAwarded());
        assertEquals(10, data.dailyPoints());
    }

    @Test
    void exhaustedBudgetAwardsNothingAndNoMilestone() {
        PlayerData data = data();
        int dailyMax = 10;

        data.record(10, UNCAPPED, MAX, dailyMax, MILESTONES);
        RecordResult result = data.record(5, UNCAPPED, MAX, dailyMax, MILESTONES);

        assertEquals(0, result.pointsAwarded());
        assertEquals(0, result.milestonesReached());
        assertEquals(10, data.dailyPoints());
    }

    @Test
    void dayRollResetsDailyPointsButKeepsWeeklyPoints() {
        PlayerData data = data();
        data.record(10, UNCAPPED, MAX, 10, MILESTONES);

        data.roll(WEEK, "2026-09-10");

        assertEquals(0, data.dailyPoints());
        assertEquals(10, data.points());
    }

    @Test
    void weekRollResetsBothWeeklyAndDailyPoints() {
        PlayerData data = data();
        data.record(10, UNCAPPED, MAX, 10, MILESTONES);

        data.roll("2026-09-14", "2026-09-14");

        assertEquals(0, data.dailyPoints());
        assertEquals(0, data.points());
    }

    @Test
    void milestonesAreComputedFromTheDailyClampedAmount() {
        PlayerData data = data();

        RecordResult result = data.record(20, UNCAPPED, 1_000_000, 5, MILESTONES);

        assertEquals(5, result.pointsAwarded());
        assertEquals(0, result.milestonesReached());
    }

    @Test
    void dailyMaxLargerThanBarMaxStillClampsWeeklyAtBarMax() {
        PlayerData data = data();
        int barMax = 5;

        RecordResult result = data.record(20, UNCAPPED, barMax, 1000, MILESTONES);

        assertEquals(barMax, data.points());
        assertEquals(barMax, result.pointsAwarded());
    }

    @Test
    void weeklyClampedAwardConsumesOnlyWhatReachedTheBar() {
        PlayerData data = data();
        int barMax = 5;

        RecordResult result = data.record(20, UNCAPPED, barMax, 1000, MILESTONES);

        assertEquals(barMax, data.points());
        assertEquals(barMax, result.pointsAwarded());
        assertEquals(5, data.dailyPoints());
    }

    private RecordResult shared(PlayerData data, ActivityDef def, int amount, int nonVoteMax) {
        return data.record(amount, def, MAX, 10, nonVoteMax, MILESTONES);
    }

    @Test
    void aForcedVoteDoesNotWidenTheNonVoteShare() {
        PlayerData data = data();
        forced(data, VOTE, 5, MAX);

        int nonVote = shared(data, UNCAPPED, 6, 5).pointsAwarded() + shared(data, UNCAPPED, 7, 5).pointsAwarded();

        assertEquals(5, nonVote);
        assertEquals(0, data.votePoints());
    }

    @Test
    void votePointsCarriedPastARerollStillCountAsVote() {
        PlayerData data = data();
        shared(data, VOTE, 5, 5);
        shared(data, UNCAPPED, 5, 5);
        data.setClaimedPoints(8);

        data.reroll(List.of("free", "vote"), MAX);

        assertEquals(8, data.dailyPoints());
        assertEquals(4, data.votePoints());
        assertEquals(1, shared(data, UNCAPPED, 13, 5).pointsAwarded());
        assertEquals(1, shared(data, VOTE, 5, 5).pointsAwarded());
        assertEquals(10, data.dailyPoints());
    }

    @Test
    void theDayRollClearsVotePoints() {
        PlayerData data = data();
        shared(data, VOTE, 5, 5);

        data.roll(WEEK, "2026-09-10");

        assertEquals(0, data.votePoints());
    }

    @Test
    void nonVoteActivitiesStopAtTheirShareAndVoteFillsTheRest() {
        PlayerData data = data();

        assertEquals(5, shared(data, UNCAPPED, 13, 5).pointsAwarded());
        assertEquals(Recorded.VOTE_SHARE, shared(data, UNCAPPED, 1, 5).outcome());
        assertEquals(5, shared(data, VOTE, 5, 5).pointsAwarded());
        assertEquals(10, data.dailyPoints());
    }

    @Test
    void votingFirstLeavesTheNonVoteShareOpen() {
        PlayerData data = data();

        assertEquals(5, shared(data, VOTE, 5, 5).pointsAwarded());
        assertEquals(5, shared(data, UNCAPPED, 13, 5).pointsAwarded());
        assertEquals(10, data.dailyPoints());
    }

    @Test
    void nonVotePointsAlreadyOverTheShareAreKept() {
        PlayerData data = new PlayerData(8, 8, WEEK, DAY, 0, Map.of("free", 8));

        assertEquals(0, shared(data, UNCAPPED, 3, 5).pointsAwarded());
        assertEquals(2, shared(data, VOTE, 5, 5).pointsAwarded());
        assertEquals(10, data.dailyPoints());
    }

    @Test
    void aZeroVoteShareIsTheOldBehaviour() {
        PlayerData data = data();

        assertEquals(10, shared(data, UNCAPPED, 13, 10).pointsAwarded());
        assertEquals(0, shared(data, VOTE, 5, 10).pointsAwarded());
    }

    @Test
    void zeroDailyBudgetAwardsNothing() {
        PlayerData data = data();

        RecordResult result = data.record(5, UNCAPPED, MAX, 0, MILESTONES);

        assertEquals(0, result.pointsAwarded());
        assertEquals(0, data.dailyPoints());
    }

    @Test
    void dailyPointsAlreadyOverTheLoweredMaxNeverGoesNegativeOrAwards() {
        PlayerData data = new PlayerData(0, 15, WEEK, DAY, 0, java.util.Map.of());

        RecordResult result = data.record(5, UNCAPPED, MAX, 10, MILESTONES);

        assertEquals(0, result.pointsAwarded());
        assertEquals(15, data.dailyPoints());
    }

    @Test
    void aCreditedPointReportsPlainSuccess() {
        assertEquals(Recorded.RECORDED, record(data(), VOTE, 1).outcome());
    }

    @Test
    void partialProgressTowardsTheNextPointIsNotACap() {
        assertEquals(Recorded.RECORDED, record(data(), INSTRUMENT, 1).outcome());
    }

    @Test
    void anActivityAtItsOwnDailyCapSaysSo() {
        PlayerData data = data();
        record(data, VOTE, 5);

        assertEquals(Recorded.ACTIVITY_CAP, record(data, VOTE, 1).outcome());
    }

    @Test
    void anActivityCapWithMultiPointAwardsStopsAtItsCapPoints() {
        ActivityDef cappedAtOne =
            new ActivityDef("richcap", "Rich Cap", Material.STONE, null, 1, 5, 1);
        PlayerData data = data();

        assertEquals(5, record(data, cappedAtOne, 1).pointsAwarded());
        assertEquals(Recorded.ACTIVITY_CAP, record(data, cappedAtOne, 1).outcome());

        ActivityDef cappedAtTwo =
            new ActivityDef("richcap2", "Rich Cap Two", Material.STONE, null, 1, 5, 2);
        PlayerData data2 = data();

        assertEquals(5, record(data2, cappedAtTwo, 1).pointsAwarded());
        assertEquals(5, record(data2, cappedAtTwo, 1).pointsAwarded());
    }

    @Test
    void aSpentDailyBudgetSaysSo() {
        PlayerData data = data();

        assertEquals(Recorded.RECORDED, data.record(3, UNCAPPED, MAX, 3, MILESTONES).outcome());
        assertEquals(Recorded.DAILY_MAX, data.record(1, UNCAPPED, MAX, 3, MILESTONES).outcome());
    }

    @Test
    void aFullWeeklyBarSaysSo() {
        PlayerData data = data();

        assertEquals(Recorded.RECORDED, data.record(MAX, UNCAPPED, MAX, DAILY_MAX, MILESTONES).outcome());
        assertEquals(Recorded.WEEKLY_MAX, data.record(1, UNCAPPED, MAX, DAILY_MAX, MILESTONES).outcome());
    }

    @Test
    void pointsExactlyOnAMilestoneOwesIt() {
        assertEquals(List.of(10), PlayerData.due(10, 0, MILESTONES));
    }

    @Test
    void reachingTheSecondMilestoneOwesOnlyWhatWasNotYetClaimed() {
        assertEquals(List.of(20), PlayerData.due(20, 10, MILESTONES));
    }

    @Test
    void dueReturnsAscendingEvenWhenMilestonesAreUnsorted() {
        assertEquals(List.of(10, 20), PlayerData.due(30, 0, List.of(20, 10)));
    }

    @Test
    void everythingClaimedOwesNothingEvenWithPointsToSpare() {
        assertEquals(List.of(), PlayerData.due(50, 20, MILESTONES));
    }

    @Test
    void claimedAboveCurrentPointsOwesNothingAndNeverGoesNegative() {
        assertEquals(List.of(), PlayerData.due(5, 100, MILESTONES));
    }

    @Test
    void anEmptyMilestoneListIsNeverDueAndNeverCountsAsReached() {
        PlayerData data = data();

        assertEquals(List.of(), PlayerData.due(100, 0, List.of()));
        assertEquals(0, data.claimable(List.of()));
        assertEquals(0, data.record(25, UNCAPPED, MAX, DAILY_MAX, List.of()).milestonesReached());
    }

    @Test
    void oneRecordCallJumpingPastBothMilestonesCountsBothAsReached() {
        PlayerData data = data();

        RecordResult result = data.record(25, UNCAPPED, 1_000_000, 1_000_000, MILESTONES);

        assertEquals(2, result.milestonesReached());
    }

    @Test
    void theSameTwoMilestonesComeDueRegardlessOfPace() {
        PlayerData playerA = new PlayerData(WEEK, DAY);
        record(playerA, UNCAPPED, 10);
        playerA.roll(WEEK, "2026-09-10");
        record(playerA, UNCAPPED, 10);

        PlayerData playerB = new PlayerData(WEEK, DAY);
        record(playerB, UNCAPPED, 5);
        playerB.roll(WEEK, "2026-09-10");
        record(playerB, UNCAPPED, 5);
        playerB.roll(WEEK, "2026-09-11");
        record(playerB, UNCAPPED, 5);
        playerB.roll(WEEK, "2026-09-12");
        record(playerB, UNCAPPED, 5);

        assertEquals(20, playerA.points());
        assertEquals(20, playerB.points());
        assertEquals(List.of(10, 20), PlayerData.due(playerA.points(), playerA.claimedPoints(), MILESTONES));
        assertEquals(List.of(10, 20), PlayerData.due(playerB.points(), playerB.claimedPoints(), MILESTONES));
    }

    private static List<String> ids(int count) {
        List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add("a" + i);
        }
        return ids;
    }

    @Test
    void aDrawIsEightDistinctIdsOutOfMany() {
        List<String> drawn = PlayerData.draw(ids(30), List.of(), new Random(7));

        assertEquals(PlayerData.TASKS_PER_DAY, drawn.size());
        assertEquals(drawn.size(), new HashSet<>(drawn).size());
        assertTrue(ids(30).containsAll(drawn));
    }

    @Test
    void aDrawOutOfFewerIdsTakesAllOfThem() {
        List<String> drawn = PlayerData.draw(ids(4), List.of(), new Random(7));

        assertEquals(4, drawn.size());
        assertEquals(new HashSet<>(ids(4)), new HashSet<>(drawn));
        assertEquals(List.of(), PlayerData.draw(List.of(), List.of(), new Random(7)));
    }

    @Test
    void tasksAreOnlyDrawnOnce() {
        PlayerData data = data();

        assertTrue(data.ensureTasks(ids(30), List.of(), new Random(1)));
        List<String> first = List.copyOf(data.tasks());

        assertFalse(data.ensureTasks(ids(30), List.of(), new Random(2)));
        assertEquals(first, data.tasks());
    }

    @Test
    void onlyARevealedTaskReadsAsRevealed() {
        PlayerData data = data();
        data.ensureTasks(ids(30), List.of(), new Random(1));

        assertTrue(data.reveal(3));

        for (int slot = 0; slot < data.tasks().size(); slot++) {
            assertEquals(slot == 3, data.isRevealed(data.tasks().get(slot)), "slot " + slot);
        }
        assertFalse(data.reveal(3), "a second reveal of the same slot changes nothing");
        assertFalse(data.reveal(PlayerData.TASKS_PER_DAY), "an empty slot cannot be revealed");
    }

    @Test
    void aNewDayClearsTheDrawAndEveryRevealedFlag() {
        PlayerData data = data();
        data.ensureTasks(ids(30), List.of(), new Random(1));
        data.reveal(0);

        assertTrue(data.roll(WEEK, "2026-09-10"));

        assertEquals(List.of(), data.tasks());
        assertEquals(Set.of(), data.revealed());
        assertTrue(data.ensureTasks(ids(30), List.of(), new Random(2)), "the next day draws again");
    }

    @Test
    void aNewWeekClearsTheDrawToo() {
        PlayerData data = data();
        data.ensureTasks(ids(30), List.of(), new Random(1));
        data.reveal(0);

        assertTrue(data.roll("2026-09-14", DAY));

        assertEquals(List.of(), data.tasks());
        assertEquals(Set.of(), data.revealed());
    }

    @Test
    void aResetClearsTheDraw() {
        PlayerData data = data();
        data.ensureTasks(ids(30), List.of(), new Random(1));
        data.reveal(0);

        data.reset(WEEK, DAY);

        assertEquals(List.of(), data.tasks());
        assertEquals(Set.of(), data.revealed());
    }

    @Test
    void theStoredConstructorKeepsOnlyRevealedFlagsThatAreTasks() {
        PlayerData data = new PlayerData(0, 0, WEEK, DAY, 0, java.util.Map.of(),
            List.of("vote", "quest"), List.of("quest", "stranger"));

        assertEquals(List.of("vote", "quest"), data.tasks());
        assertTrue(data.isRevealed("quest"));
        assertFalse(data.isRevealed("stranger"));
    }

    @Test
    void aRemovedActivityIsDroppedAndTheDrawToppedBackUp() {
        PlayerData data = new PlayerData(0, 0, WEEK, DAY, 0, java.util.Map.of(),
            List.of("a0", "gone", "a1", "a2", "a3", "a4", "a5"), List.of("gone", "a1"));

        assertTrue(data.ensureTasks(ids(30), List.of(), new Random(3)));

        assertEquals(PlayerData.TASKS_PER_DAY, data.tasks().size());
        assertFalse(data.tasks().contains("gone"), "a removed activity stays in the draw");
        assertEquals(data.tasks().size(), new HashSet<>(data.tasks()).size(), "the top-up repeats an id");
        assertTrue(ids(30).containsAll(data.tasks()));
        assertEquals(List.of("a0", "a1", "a2", "a3", "a4", "a5"), data.tasks().subList(0, 6));
    }

    @Test
    void aRefilledSlotIsUnrevealedAndTheDroppedFlagIsDiscarded() {
        PlayerData data = new PlayerData(0, 0, WEEK, DAY, 0, java.util.Map.of(),
            List.of("a0", "gone", "a1", "a2", "a3", "a4", "a5"), List.of("gone", "a1"));

        data.ensureTasks(ids(30), List.of(), new Random(3));

        assertEquals(Set.of("a1"), data.revealed());
        assertFalse(data.isRevealed("gone"));
        assertFalse(data.isRevealed(data.tasks().get(6)), "the refilled slot is revealed");
    }

    @Test
    void aDrawCannotBeToppedUpPastWhatIsLoaded() {
        PlayerData data = new PlayerData(0, 0, WEEK, DAY, 0, java.util.Map.of(),
            List.of("a0", "gone", "a1"), List.of());

        assertTrue(data.ensureTasks(ids(2), List.of(), new Random(3)));
        assertEquals(List.of("a0", "a1"), data.tasks());
    }

    private static Set<Integer> guaranteedSlots(List<String> ids, List<String> guaranteed, String id) {
        Set<Integer> slots = new HashSet<>();
        Random random = new Random(11);
        for (int i = 0; i < 200; i++) {
            List<String> drawn = PlayerData.draw(ids, guaranteed, random);
            assertTrue(drawn.contains(id), "a guaranteed id was left out of the draw: " + drawn);
            assertEquals(drawn.size(), new HashSet<>(drawn).size(), "the draw repeats an id: " + drawn);
            slots.add(drawn.indexOf(id));
        }
        return slots;
    }

    @Test
    void aGuaranteedIdIsAlwaysDrawnAtARandomSlot() {
        Set<Integer> slots = guaranteedSlots(ids(30), List.of("a7"), "a7");

        assertTrue(slots.size() > 1, "the guaranteed id always landed in slot " + slots);
        for (Integer slot : slots) {
            assertTrue(slot >= 0 && slot < PlayerData.TASKS_PER_DAY, "slot out of range: " + slot);
        }
    }

    @Test
    void theRestOfADrawIsDistinctAndNeverTheGuaranteedIdAgain() {
        List<String> drawn = PlayerData.draw(ids(30), List.of("a7"), new Random(5));

        assertEquals(PlayerData.TASKS_PER_DAY, drawn.size());
        assertEquals(1, drawn.stream().filter("a7"::equals).count());
        assertEquals(drawn.size(), new HashSet<>(drawn).size());
        assertTrue(ids(30).containsAll(drawn));
    }

    @Test
    void fewerLoadedIdsThanSlotsStillIncludesTheGuaranteedOne() {
        List<String> drawn = PlayerData.draw(ids(3), List.of("a1"), new Random(5));

        assertEquals(new HashSet<>(ids(3)), new HashSet<>(drawn));
    }

    @Test
    void aGuaranteedIdThatIsNotLoadedIsSimplyNotDrawn() {
        List<String> drawn = PlayerData.draw(ids(30), List.of("ghost"), new Random(5));

        assertEquals(PlayerData.TASKS_PER_DAY, drawn.size());
        assertFalse(drawn.contains("ghost"));
        assertTrue(ids(30).containsAll(drawn));
    }

    @Test
    void moreGuaranteedIdsThanSlotsFillTheWholeDraw() {
        List<String> guaranteed = ids(9);
        Set<String> seen = new HashSet<>();
        Random random = new Random(13);
        for (int i = 0; i < 200; i++) {
            List<String> drawn = PlayerData.draw(ids(30), guaranteed, random);

            assertEquals(PlayerData.TASKS_PER_DAY, drawn.size());
            assertEquals(drawn.size(), new HashSet<>(drawn).size());
            assertTrue(guaranteed.containsAll(drawn), "a non-guaranteed id got in: " + drawn);
            seen.addAll(drawn);
        }

        assertEquals(new HashSet<>(guaranteed), seen, "some guaranteed ids were never chosen");
    }

    @Test
    void aPersistedDrawWithoutTheGuaranteedIdGainsItAndKeepsTheRest() {
        PlayerData data = new PlayerData(0, 0, WEEK, DAY, 0, java.util.Map.of(),
            List.of("a0", "a1", "a2", "a3", "a4", "a5", "a6", "a7"), List.of("a1", "a2"));

        assertTrue(data.ensureTasks(ids(30), List.of("a9"), new Random(4)));

        assertEquals(PlayerData.TASKS_PER_DAY, data.tasks().size());
        assertTrue(data.tasks().contains("a9"));
        assertTrue(data.tasks().containsAll(List.of("a1", "a2")), "a revealed task was taken over");
        assertEquals(Set.of("a1", "a2"), data.revealed(), "a revealed flag was lost");
        assertEquals(7, data.tasks().stream().filter(id -> !id.equals("a9")).count());
    }

    @Test
    void aShortPersistedDrawGainsTheGuaranteedIdAndIsToppedUp() {
        PlayerData data = new PlayerData(0, 0, WEEK, DAY, 0, java.util.Map.of(),
            List.of("a0", "gone", "a1"), List.of("a1"));

        assertTrue(data.ensureTasks(ids(30), List.of("a9"), new Random(4)));

        assertEquals(PlayerData.TASKS_PER_DAY, data.tasks().size());
        assertTrue(data.tasks().contains("a9"));
        assertTrue(data.tasks().containsAll(List.of("a0", "a1")));
        assertEquals(Set.of("a1"), data.revealed());
    }

    @Test
    void aDrawThatAlreadyHoldsTheGuaranteedIdIsLeftAlone() {
        PlayerData data = data();
        data.ensureTasks(ids(30), List.of("a9"), new Random(4));
        List<String> first = List.copyOf(data.tasks());

        assertFalse(data.ensureTasks(ids(30), List.of("a9"), new Random(6)));
        assertEquals(first, data.tasks());
    }

    @Test
    void aRerollTakesTodayBackOffTheWeeklyBarButNeverBelowWhatWasClaimed() {
        PlayerData data = new PlayerData(12, 5, "w", "d", 10, Map.of("a1", 3),
            List.of("a1", "a2"), List.of("a1"));

        data.reroll(List.of("a3", "a4"), 50);

        assertEquals(10, data.points());
        assertEquals(3, data.dailyPoints());
        assertEquals(10, data.claimedPoints());
        assertTrue(data.daily().isEmpty());
        assertEquals(List.of("a3", "a4"), data.tasks());
        assertTrue(data.revealed().isEmpty());
        assertEquals(1, data.rerolls());
    }

    @Test
    void aDayRolloverGivesTheRerollBack() {
        PlayerData data = data();
        data.reroll(List.of("a1"), 50);
        assertEquals(1, data.rerolls());

        assertTrue(data.roll(WEEK, "2026-09-10"));
        assertEquals(0, data.rerolls());
    }

    @Test
    void aWeekRolloverGivesTheRerollBackEvenWithTheSameDayKey() {
        PlayerData data = data();
        data.reroll(List.of("a1"), 50);
        assertEquals(1, data.rerolls());

        assertTrue(data.roll("2026-W99", DAY));
        assertEquals(0, data.rerolls());
    }

    @Test
    void anOrdinaryRerollDropsTheWeeklyTotalByExactlyTodaysPoints() {
        PlayerData data = new PlayerData(20, 6, "w", "d", 5, Map.of("a1", 3),
            List.of("a1", "a2"), List.of("a1"));

        data.reroll(List.of("a3"), 50);

        assertEquals(14, data.points());
        assertEquals(5, data.claimedPoints());
        assertEquals(0, data.dailyPoints());
    }

    @Test
    void aFullyFlooredRerollRefundsNothingAndCarriesTheWholeDayForward() {
        PlayerData data = new PlayerData(10, 10, "w", "d", 10, Map.of("a1", 3),
            List.of("a1"), List.of("a1"));

        data.reroll(List.of("a2"), 50);

        assertEquals(10, data.points());
        assertEquals(10, data.dailyPoints());
        assertEquals(10, data.claimedPoints());
        assertTrue(data.daily().isEmpty());
    }

    @Test
    void aRerollNeverRaisesTheWeeklyTotalAboveTheBarMax() {
        PlayerData data = new PlayerData(8, 4, "w", "d", 20, Map.of(),
            List.of("a1"), List.of());

        data.reroll(List.of("a2"), 8);

        assertEquals(8, data.points());
        assertEquals(4, data.dailyPoints());
    }

    @Test
    void aRefundLargerThanDailyPointsFloorsAtZero() {
        PlayerData data = new PlayerData(20, 5, "w", "d", 0, Map.of(),
            List.of("a1"), List.of());

        data.reroll(List.of("a2"), 8);

        assertEquals(8, data.points());
        assertEquals(0, data.dailyPoints());
    }

    @Test
    void aRerollThatRaisesPointsDoesNotIncreaseDailyPoints() {
        PlayerData data = new PlayerData(60, 10, "w", "d", 80, Map.of(),
            List.of("a1"), List.of());

        data.reroll(List.of("a2"), 100);

        assertEquals(80, data.points());
        assertEquals(10, data.dailyPoints());
    }

    @Test
    void aRerollWithNoDailyPointsChangesNoPoints() {
        PlayerData data = new PlayerData(15, 0, "w", "d", 5, Map.of(),
            List.of("a1"), List.of());

        data.reroll(List.of("a2"), 50);

        assertEquals(15, data.points());
        assertEquals(5, data.claimedPoints());
        assertEquals(0, data.dailyPoints());
    }

    @Test
    void aSecondRerollTheSameDayIncrementsTheCounterAgain() {
        PlayerData data = data();

        data.reroll(List.of("a1"), 50);
        data.reroll(List.of("a2"), 50);

        assertEquals(2, data.rerolls());
        assertEquals(List.of("a2"), data.tasks());
    }

    @Test
    void aDrawnListCannotBeMutatedByItsCaller() {
        List<String> drawn = PlayerData.draw(ids(30), List.of(), new Random(7));

        assertThrows(UnsupportedOperationException.class, () -> drawn.add("a99"));
    }

    @Test
    void theDailyRewardFlagIsClearedByTheNextDayAndTheNextWeek() {
        PlayerData data = new PlayerData("2026-W38", "2026-09-19");
        data.setDailyRewardClaimed(true);
        data.roll("2026-W38", "2026-09-19");
        assertTrue(data.dailyRewardClaimed());

        data.roll("2026-W38", "2026-09-20");
        assertFalse(data.dailyRewardClaimed());

        data.setDailyRewardClaimed(true);
        data.roll("2026-W39", "2026-09-20");
        assertFalse(data.dailyRewardClaimed());
    }

    @Test
    void aRerollKeepsTheDailyRewardFlag() {
        PlayerData data = new PlayerData("2026-W38", "2026-09-19");
        data.setDailyRewardClaimed(true);
        data.reroll(List.of("a1"), 50);
        assertTrue(data.dailyRewardClaimed());
    }

    @Test
    void aResetKeepsTodaysDailyRewardFlagButNotAnEarlierDays() {
        PlayerData data = new PlayerData("2026-W38", "2026-09-19");
        data.setDailyRewardClaimed(true);
        data.reset("2026-W38", "2026-09-19");
        assertTrue(data.dailyRewardClaimed());

        data.reset("2026-W38", "2026-09-20");
        assertFalse(data.dailyRewardClaimed());
    }

    @Test
    void allRevealedNeedsEveryTaskOfANonEmptyDraw() {
        PlayerData data = new PlayerData(0, 0, "w", "d", 0, Map.of(), List.of("a", "b"), List.of("a"));
        assertFalse(data.allRevealed());
        data.reveal(1);
        assertTrue(data.allRevealed());
        assertFalse(new PlayerData("w", "d").allRevealed());
    }
    @Test void moreGuaranteedTasksThanAvailableSlotsLeaveTheExistingGuaranteedDrawStable() {
        List<String> selected=ids(PlayerData.TASKS_PER_DAY);
        PlayerData data=new PlayerData(0,0,WEEK,DAY,0,Map.of(),selected,List.of());
        assertFalse(data.ensureTasks(ids(30),ids(9),new Random(1)));
        assertEquals(selected,data.tasks());
    }


    @Test
    void thePointForBeingActiveStaysInsideTheDayAndIsPaidOnce() {
        PlayerData data = new PlayerData(5, 10, WEEK, DAY, 0, java.util.Map.of());
        assertFalse(data.addActiveMinute(2));
        assertTrue(data.addActiveMinute(2));
        assertEquals(0, data.creditActive(1, 50, 10, 10, List.of()).pointsAwarded(), "the day is full");
        assertEquals(0, data.creditActive(1, 50, 20, 10, List.of()).pointsAwarded(), "the rest is for votes");
        assertTrue(data.addActiveMinute(2), "it is still unpaid");

        assertEquals(new RecordResult(1, 1, Recorded.RECORDED), data.creditActive(1, 50, 20, 20, List.of(6)));

        assertEquals(6, data.points());
        assertEquals(11, data.dailyPoints());
        assertTrue(data.dailyPointPaid());
        assertFalse(data.addActiveMinute(2));
        data.reset(WEEK, DAY);
        assertEquals(0, data.activeMinutes());
        assertFalse(data.dailyPointPaid());
        data.setActive(3, true);
        data.roll("another week", DAY);
        assertEquals(0, data.activeMinutes());
    }
}
